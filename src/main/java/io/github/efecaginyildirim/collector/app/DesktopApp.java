package io.github.efecaginyildirim.collector.app;

import io.github.efecaginyildirim.collector.credential.CredentialStore;
import io.github.efecaginyildirim.collector.ui.CollectorService;
import io.github.efecaginyildirim.collector.ui.RunningInstance;
import io.github.efecaginyildirim.collector.ui.SettingsStore;
import io.github.efecaginyildirim.collector.ui.SingleInstance;
import io.github.efecaginyildirim.collector.ui.UiServer;
import io.github.efecaginyildirim.collector.update.Edition;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.window.AppWindow;
import io.github.efecaginyildirim.collector.window.Background;
import io.github.efecaginyildirim.collector.window.WindowText;
import io.github.efecaginyildirim.collector.window.WindowToolkit;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * The desktop app: the local web UI in the app's own window, or in the browser where no window can be
 * opened.
 *
 * <p>There is one instance per data folder. A second launch brings the running one to the front and
 * ends, or takes over if the running one is another version in the background. Closing the window ends the
 * app, unless the user wants the daily collection to go on.
 */
final class DesktopApp {

    /** Longer than a running instance may take to close its database. */
    private static final Duration HANDOVER_PATIENCE = Duration.ofSeconds(35);
    private static final System.Logger LOG = System.getLogger(DesktopApp.class.getName());

    /**
     * What the app uses outside of itself and its data folder.
     *
     * @param credentials the credential store of the system, if it has one
     * @param browser     opens a link in the user's browser, where there is no window, and tells whether that worked
     * @param edition     the app's own version and where to look for newer ones; empty if it does not know its version
     */
    record Surroundings(Optional<CredentialStore> credentials, Predicate<URI> browser, Optional<Edition> edition) { }

    private final Path dataDirectory;
    private final int port;
    private final PrintStream out;
    private final Surroundings around;
    private final WindowToolkit toolkit;
    private final Duration patience;

    /** Counted down once nothing is open any more, so that the process may end. */
    private final CountDownLatch dataSafe = new CountDownLatch(1);
    private volatile Runnable ending = () -> { };
    private volatile boolean stopping;

    /**
     * @param dataDirectory where settings, databases and logs are kept
     * @param port          port of the local UI server, 0 for any free one
     * @param out           where messages for a terminal go
     * @param around        what the app uses outside of itself
     * @param toolkit       opens the app's window
     */
    DesktopApp(Path dataDirectory, int port, PrintStream out, Surroundings around, WindowToolkit toolkit) {
        this(dataDirectory, port, out, around, toolkit, HANDOVER_PATIENCE);
    }

    /** With a different time to wait for a running instance that does not answer; for tests. */
    DesktopApp(Path dataDirectory, int port, PrintStream out, Surroundings around, WindowToolkit toolkit, Duration patience) {
        this.dataDirectory = dataDirectory;
        this.port = port;
        this.out = out;
        this.around = around;
        this.toolkit = toolkit;
        this.patience = patience;
    }

    /**
     * Runs the app until the user closes it. The window belongs to the calling thread, which has to
     * be the process's first thread on macOS.
     *
     * @return process exit code
     * @throws IOException          if the app cannot start and there is no window to say so
     * @throws InterruptedException if interrupted while waiting
     */
    int run() throws IOException, InterruptedException {
        try {
            Optional<SingleInstance> instance = becomeOnlyInstance();
            if (instance.isEmpty()) {
                return 0;
            }
            try (Backend backend = new Backend(instance)) {
                // the window and the database take about as long to open, so neither waits for the other
                Thread.ofPlatform().name("prepare").start(backend::prepare);
                Optional<AppWindow> window = openWindow(backend);
                return window.isPresent() ? runInWindow(window.get(), backend) : runInBrowser(backend);
            }
        } catch (IOException e) {
            Backend nothing = new Backend(Optional.empty());
            AppWindow window = openWindow(nothing).orElseThrow(() -> e);
            explain(window, nothing, e);
            window.runUntilClosed();
            return 1;
        } finally {
            dataSafe.countDown();
        }
    }

    /**
     * Ends the app from another thread, as Ctrl+C does, and waits until its database is closed. It
     * does not wait for {@link #run()} to return, which an open dialog can hold up.
     */
    void stop() {
        stopping = true;
        ending.run();
        try {
            if (!dataSafe.await(30, TimeUnit.SECONDS)) {
                LOG.log(System.Logger.Level.WARNING, "the app did not close in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ─── One instance per data folder ────────────────────────────────────────────

    /** @return the lock on the data folder; empty if a running instance has it and shows the UI, or the app was stopped */
    private Optional<SingleInstance> becomeOnlyInstance() throws IOException, InterruptedException {
        long start = System.nanoTime();
        while (!stopping) {
            SingleInstance.Acquisition acquisition = SingleInstance.acquire(dataDirectory);
            if (acquisition instanceof SingleInstance.Acquired acquired) {
                return Optional.of(acquired.instance());
            }
            Optional<URI> address = ((SingleInstance.AlreadyRunning) acquisition).address();
            if (address.isPresent() && handOver(address.get())) {
                return Optional.empty();
            }
            // it is still starting, or already closing
            if (System.nanoTime() - start > patience.toNanos()) {
                throw new IOException(WindowText.NOT_RESPONDING.in(new Backend(Optional.empty()).language()));
            }
            Thread.sleep(200);
        }
        return Optional.empty();
    }

    /** @return whether the running instance could show itself */
    private boolean handOver(URI address) throws InterruptedException {
        return switch (RunningInstance.showWindow(address)) {
            case RunningInstance.Shown() -> {
                out.println("Sensor Data Collector is already running; its window is in front now.");
                yield true;
            }
            case RunningInstance.NoWindow(URI link) -> {
                out.println("Sensor Data Collector is already running.");
                openInBrowser(link);
                yield true;
            }
            case RunningInstance.MakesRoom() -> false;
            case RunningInstance.Unreachable() -> false;
        };
    }

    // ─── The two ways to show the UI ─────────────────────────────────────────────

    private int runInWindow(AppWindow window, Backend backend) {
        endWith(window::close);
        AtomicBoolean failed = new AtomicBoolean();
        Thread.ofPlatform().name("start").start(() -> {
            try {
                backend.start(Optional.of(window), window::requestClose).ifPresent(window::show);
            } catch (IOException | RuntimeException | Error e) {
                failed.set(true);
                explain(window, backend, e);
            }
        });
        window.runUntilClosed();
        return failed.get() ? 1 : 0;
    }

    private Optional<AppWindow> openWindow(Backend backend) {
        try {
            return toolkit.open(backend);
        } catch (RuntimeException | Error e) { // a double-clicked app has no console to print this to
            LOG.log(System.Logger.Level.ERROR, "the window could not be opened", e);
            throw e;
        }
    }

    private void explain(AppWindow window, Backend backend, Throwable e) {
        LOG.log(System.Logger.Level.ERROR, "the app could not start", e);
        window.fail(WindowText.START_FAILED.in(backend.language(), e.getMessage(), dataDirectory.resolve("logs")));
    }

    private int runInBrowser(Backend backend) throws IOException, InterruptedException {
        CountDownLatch quit = new CountDownLatch(1);
        endWith(quit::countDown);
        Optional<URI> link = backend.start(Optional.empty(), quit::countDown);
        if (link.isPresent()) {
            out.println("Sensor Data Collector is running at " + link.get().resolve("/"));
            out.println("Data folder: " + dataDirectory);
            out.println("Quit from Settings > Quit app, or press Ctrl+C here.");
            openInBrowser(link.get());
            quit.await();
        }
        return 0;
    }

    private void openInBrowser(URI link) {
        if (!around.browser().test(link)) {
            out.println("Open this link in your browser: " + link);
        }
    }

    private void endWith(Runnable end) {
        ending = end;
        if (stopping) {
            end.run();
        }
    }

    // ─── Behind the UI ───────────────────────────────────────────────────────────

    /** What the UI needs behind it, opened and closed as one: the data folder's lock, the collector and the UI server. */
    private final class Backend implements WindowToolkit.Host, AutoCloseable {

        private final Optional<SingleInstance> instance;
        private final SettingsStore settings = SettingsStore.in(dataDirectory, around.credentials());
        private volatile CollectorService service;
        private Optional<UpdateCheck> updates = Optional.empty();
        private volatile UiServer server;
        private boolean closed;

        Backend(Optional<SingleInstance> instance) {
            this.instance = instance;
        }

        /** Opens the database ahead of {@link #start}, which tries again and reports the problem if this fails. */
        synchronized void prepare() {
            try {
                openDatabase();
            } catch (IOException | RuntimeException e) {
                LOG.log(System.Logger.Level.DEBUG, "the database could not be opened yet", e);
            }
        }

        private void openDatabase() throws IOException {
            if (service == null && !closed) {
                service = new CollectorService(dataDirectory, Clock.systemUTC(), around.credentials());
            }
        }

        /** @return the link to the UI; empty if the app was closed before it could start */
        synchronized Optional<URI> start(Optional<AppWindow> window, Runnable onQuit) throws IOException {
            if (closed) {
                return Optional.empty();
            }
            openDatabase();
            updates = around.edition().map(edition -> new UpdateCheck(dataDirectory.resolve("update.properties"), edition,
                Clock.systemUTC(), service::updatesWanted));
            server = UiServer.start(service, updates, port, onQuit, window);
            instance.orElseThrow().publish(server.sessionUri());
            updates.ifPresent(UpdateCheck::start);
            return Optional.of(server.newLink());
        }

        @Override
        public String language() {
            return setting("ui.language", SettingsStore.LANGUAGES);
        }

        @Override
        public String colors() {
            return setting("ui.colors", SettingsStore.COLORS);
        }

        private String setting(String key, List<String> choices) {
            try {
                return settings.load().get(key);
            } catch (RuntimeException e) { // unreadable settings are reported by the start itself
                return choices.get(0);
            }
        }

        @Override
        public Path webViewFolder() {
            return dataDirectory.resolve("webview");
        }

        @Override
        public Path placeFile() {
            return dataDirectory.resolve("window.properties");
        }

        @Override
        public boolean collecting() {
            CollectorService running = service;
            return running != null && running.status().running();
        }

        @Override
        public URI newLink() {
            return server.newLink();
        }

        @Override
        public Optional<Background> background() {
            try {
                return Optional.ofNullable(service).flatMap(CollectorService::background);
            } catch (RuntimeException e) { // then closing the window ends the app, as it does by default
                LOG.log(System.Logger.Level.WARNING, "cannot tell whether the app should go on without its window", e);
                return Optional.empty();
            }
        }

        @Override
        public void closing() {
            close();
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (server != null) {
                    server.close();
                }
                updates.ifPresent(UpdateCheck::close);
                if (service != null) {
                    service.close();
                }
            } finally {
                instance.ifPresent(SingleInstance::close);
                dataSafe.countDown();
            }
        }
    }
}
