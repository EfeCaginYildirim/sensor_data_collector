package io.github.efecaginyildirim.collector.app;

import io.github.efecaginyildirim.collector.credential.FakeCredentialStore;
import io.github.efecaginyildirim.collector.ui.SingleInstance;
import io.github.efecaginyildirim.collector.update.Edition;
import io.github.efecaginyildirim.collector.update.Releases;
import io.github.efecaginyildirim.collector.update.Version;
import io.github.efecaginyildirim.collector.window.AppWindow;
import io.github.efecaginyildirim.collector.window.FakeWindow;
import io.github.efecaginyildirim.collector.window.WindowToolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.StreamHandler;

import static org.junit.jupiter.api.Assertions.*;

/** The life of the desktop app, with a fake window and a fake browser. */
@Timeout(30)
class DesktopAppTest {

    @TempDir
    Path dir;
    final FakeWindow window = new FakeWindow();
    final FakeCredentialStore keychain = new FakeCredentialStore();
    final AtomicInteger looks = new AtomicInteger();
    volatile Releases github = () -> new Version(2, 4, 0, true);
    final CompletableFuture<URI> browser = new CompletableFuture<>();
    final ByteArrayOutputStream console = new ByteArrayOutputStream();
    final List<CompletableFuture<Integer>> apps = new ArrayList<>();
    final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

    @AfterEach
    void closeEverything() {
        window.close();
        apps.forEach(app -> app.completeOnTimeout(-1, 20, TimeUnit.SECONDS).join());
    }

    // ─── In a window ─────────────────────────────────────────────────────────────

    @Test
    void theWindowShowsTheSignedInUiAndClosingItEndsTheApp() throws Exception {
        CompletableFuture<Integer> app = launchInWindow();
        URI page = window.awaitPage();
        assertEquals(200, send(page, "GET", "/api/status", "").statusCode(), "the link signs the window in");
        assertTrue(Files.exists(dir.resolve("instance.url")));

        window.close();

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
        assertThrows(IOException.class, () -> get(page), "the server is gone");
        assertFalse(Files.exists(dir.resolve("instance.url")));
        assertInstanceOf(SingleInstance.Acquired.class, SingleInstance.acquire(dir), "the data folder is free again");
        assertFalse(browser.isDone(), "no browser is involved");
    }

    @Test
    void everythingIsClosedBeforeTheWindowIsGone() throws Exception {
        CompletableFuture<Integer> app = launchInWindow();
        URI page = window.awaitPage();

        window.host.get().closing(); // macOS ends the process right after this when the app is quit from the Dock

        assertThrows(IOException.class, () -> get(page));
        assertFalse(Files.exists(dir.resolve("instance.url")));
        try (FileChannel database = FileChannel.open(dir.resolve("data/demo.mv.db"), StandardOpenOption.WRITE)) {
            assertNotNull(database.tryLock(), "the database is closed");
        }
        window.close();
        assertEquals(0, app.get(20, TimeUnit.SECONDS), "closing twice is harmless");
    }

    @Test
    void theDatabaseOpensWhileTheWindowDoes() throws Exception {
        Path database = dir.resolve("data/demo.mv.db");
        CompletableFuture<Boolean> ready = new CompletableFuture<>();
        launch(app(h -> {
            for (int i = 0; i < 500 && !Files.exists(database); i++) {
                pause();
            }
            ready.complete(Files.exists(database));
            return window.open(h);
        }));

        assertTrue(ready.get(20, TimeUnit.SECONDS), "the start is quicker if neither waits for the other");
        assertEquals(303, get(window.awaitPage()).statusCode());
    }

    @Test
    void thePasswordOfAnOlderVersionMovesToTheCredentialStore() throws Exception {
        Files.writeString(dir.resolve("settings.properties"), "api.password=s3cret");

        launchInWindow();
        while (keychain.entries.isEmpty()) {
            Thread.sleep(10);
        }

        assertEquals(List.of("s3cret"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void theAppLooksForANewVersionIfTheUserWantsThat() throws Exception {
        Files.writeString(dir.resolve("settings.properties"), "updates.enabled=true");
        launchInWindow();
        URI page = window.awaitPage();

        while (!send(page, "GET", "/api/status", "").body().contains("\"newer\":\"2.4.0\"")) {
            Thread.sleep(10);
        }

        assertEquals(1, looks.get());
        assertTrue(Files.exists(dir.resolve("update.properties")), "the next start knows about it");
    }

    @Test
    void withoutTheConsentOfTheUserItNeverLooks() throws Exception {
        CompletableFuture<Integer> app = launchInWindow();
        assertTrue(send(window.awaitPage(), "GET", "/api/status", "").body().contains("\"updates\""));
        window.close();
        assertEquals(0, app.get(20, TimeUnit.SECONDS));

        assertEquals(0, looks.get());
    }

    @Test
    void closingTheAppGivesUpALookThatStillWaits() throws Exception {
        Files.writeString(dir.resolve("settings.properties"), "updates.enabled=true");
        CountDownLatch givenUp = new CountDownLatch(1);
        github = () -> {
            try {
                new CountDownLatch(1).await(); // no answer
                return null;
            } finally {
                givenUp.countDown();
            }
        };
        CompletableFuture<Integer> app = launchInWindow();
        while (looks.get() == 0) {
            Thread.sleep(10);
        }

        window.close();

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
        assertTrue(givenUp.await(20, TimeUnit.SECONDS));
    }

    @Test
    void aWindowThatCannotOpenLeavesTheDataFolderFree() throws Exception {
        CompletableFuture<Integer> app = launch(app(h -> {
            throw new IllegalStateException("no web view");
        }));

        ExecutionException e = assertThrows(ExecutionException.class, () -> app.get(20, TimeUnit.SECONDS));

        assertEquals("no web view", e.getCause().getMessage());
        assertInstanceOf(SingleInstance.Acquired.class, SingleInstance.acquire(dir));
        Path database = dir.resolve("data/demo.mv.db");
        if (Files.exists(database)) {
            try (FileChannel file = FileChannel.open(database, StandardOpenOption.WRITE)) {
                assertNotNull(file.tryLock(), "the database is closed");
            }
        }
        apps.clear();
    }

    @Test
    void aWindowLibraryThatDoesNotLoadIsLogged() throws Exception {
        UnsatisfiedLinkError missing = new UnsatisfiedLinkError("no swt in java.library.path");
        List<LogRecord> log = new CopyOnWriteArrayList<>();
        Logger logger = Logger.getLogger(DesktopApp.class.getName());
        Handler handler = new StreamHandler() {
            @Override
            public void publish(LogRecord entry) {
                log.add(entry);
            }
        };
        logger.addHandler(handler);
        try {
            CompletableFuture<Integer> app = launch(app(h -> {
                throw missing;
            }));
            assertSame(missing, assertThrows(ExecutionException.class, () -> app.get(20, TimeUnit.SECONDS)).getCause());
        } finally {
            logger.removeHandler(handler);
        }
        apps.clear();
        assertTrue(log.stream().anyMatch(entry -> entry.getLevel() == Level.SEVERE && entry.getThrown() == missing),
            "a double-clicked app has no console, so the log is the only trace");
    }

    @Test
    void theQuitButtonClosesTheWindowTheWayItsCloseButtonDoes() throws Exception {
        CompletableFuture<Integer> app = launchInWindow();

        assertEquals(202, post(window.awaitPage(), "/api/shutdown", "{}").statusCode());

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
        assertEquals(1, window.closeRequests.get());
    }

    @Test
    void theWindowKnowsTheLanguageTheColoursAndWhetherACollectionRuns() throws Exception {
        launchInWindow();
        assertEquals("en", window.host.get().language(), "known before the server is up");
        assertEquals("system", window.host.get().colors());
        URI page = window.awaitPage();
        assertFalse(window.host.get().collecting());

        send(page, "PUT", "/api/language", "{\"language\":\"fr\"}");
        assertEquals("fr", window.host.get().language());

        send(page, "PUT", "/api/settings", "{\"ui.colors\":\"dark\",\"demo.monitors\":\"100\",\"demo.history-days\":\"3650\"}");
        assertEquals("dark", window.host.get().colors());
        assertEquals(202, post(page, "/api/runs", "{}").statusCode());
        assertTrue(window.host.get().collecting());
    }

    @Test
    void aSecondLaunchBringsTheWindowToTheFront() throws Exception {
        launchInWindow();
        window.awaitPage();

        assertEquals(0, app(h -> fail("no second window")).run());

        assertEquals(1, window.broughtToFront.get());
        assertFalse(browser.isDone());
    }

    // ─── After the window is closed ──────────────────────────────────────────────

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true"})
    void closingTheWindowEndsTheAppUnlessTheUserWantsTheDailyCollectionToGoOn(String daily, String afterClosing) throws Exception {
        Files.writeString(dir.resolve("settings.properties"), "schedule.enabled=" + daily + "\nui.background=" + afterClosing);
        CompletableFuture<Integer> app = launchInWindow();
        window.awaitPage();

        window.pressCloseButton();

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    @Test
    void ifTheUserWantsThatTheAppGoesOnWithoutItsWindow() throws Exception {
        goOnInBackground();
        URI page = window.awaitPage();

        window.pressCloseButton();

        assertTrue(window.inBackground());
        assertEquals(202, post(page, "/api/runs", "{}").statusCode(), "it still collects");
        assertInstanceOf(SingleInstance.AlreadyRunning.class, SingleInstance.acquire(dir), "nobody else may open the database");
        while (!window.host.get().background().orElseThrow().lastStatus().equals(Optional.of("SUCCESS"))) {
            Thread.sleep(10);
        }
    }

    @Test
    void theIconKnowsTheLastCollectionFromBeforeTheStart() throws Exception {
        CompletableFuture<Integer> app = goOnInBackground();
        URI page = window.awaitPage();
        assertEquals(Optional.empty(), window.host.get().background().orElseThrow().lastStatus());
        post(page, "/api/runs", "{}");
        while (window.host.get().collecting()) {
            Thread.sleep(10);
        }
        window.close();
        app.get(20, TimeUnit.SECONDS);

        FakeWindow again = new FakeWindow();
        launch(app(again));
        again.awaitPage();

        assertEquals(Optional.of("SUCCESS"), again.host.get().background().orElseThrow().lastStatus());
        again.close();
    }

    @Test
    void quittingEndsTheAppAlsoInTheBackground() throws Exception {
        CompletableFuture<Integer> app = goOnInBackground();
        URI page = window.awaitPage();
        window.pressCloseButton();

        post(page, "/api/shutdown", "{}");

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    @Test
    void aSecondLaunchBringsTheWindowBackFromTheBackground() throws Exception {
        goOnInBackground();
        window.awaitPage();
        window.pressCloseButton();

        assertEquals(0, app(h -> fail("no second window")).run());

        assertFalse(window.inBackground());
        URI page = window.host.get().newLink(); // what the window loads then
        assertEquals(303, get(page).statusCode(), "it signs the window in again");
    }

    @Test
    void anotherVersionTakesOverFromTheOneInTheBackground() throws Exception {
        CompletableFuture<Integer> app = goOnInBackground();
        URI page = window.awaitPage();
        window.pressCloseButton();

        post(page, "/api/window/show?version=9.9", ""); // what the next version does when it starts

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
        FakeWindow next = new FakeWindow();
        launch(app(next));
        next.awaitPage();
        next.close();
    }

    @Test
    void settingsThatCannotBeReadLetTheWindowEndTheApp() throws Exception {
        CompletableFuture<Integer> app = goOnInBackground();
        window.awaitPage();
        Files.delete(dir.resolve("settings.properties"));
        Files.createDirectory(dir.resolve("settings.properties"));

        window.pressCloseButton();

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    private CompletableFuture<Integer> goOnInBackground() throws IOException {
        Files.writeString(dir.resolve("settings.properties"), "schedule.enabled=true\nui.background=true");
        return launchInWindow();
    }

    @Test
    void aSecondLaunchWhileTheFirstIsClosingWaitsAndThenStarts() throws Exception {
        SingleInstance first = ((SingleInstance.Acquired) SingleInstance.acquire(dir)).instance();
        first.publish(URI.create("http://127.0.0.1:1/?token=closing"));
        launchInWindow();
        Thread.sleep(600);
        assertFalse(window.page.isDone(), "the data folder is still in use");

        first.close();

        window.awaitPage();
    }

    @Test
    void aStartThatFailsIsExplainedInTheWindow() throws Exception {
        Files.createDirectories(dir.resolve("data"));
        Files.writeString(dir.resolve("data/demo.mv.db"), "this is not a database", StandardCharsets.UTF_8);

        CompletableFuture<Integer> app = launchInWindow();

        String message = window.failure.get(20, TimeUnit.SECONDS);
        assertTrue(message.contains("could not start"), message);
        assertTrue(message.contains(dir.resolve("logs").toString()), "where to find details: " + message);
        assertEquals(1, app.get(20, TimeUnit.SECONDS));
        assertInstanceOf(SingleInstance.Acquired.class, SingleInstance.acquire(dir));
    }

    @Test
    void aDataFolderThatCannotBeUsedIsExplainedInTheWindow() throws Exception {
        Path file = Files.writeString(dir.resolve("file"), "");
        dir = file.resolve("folder-inside-a-file");

        assertEquals(1, launchInWindow().get(20, TimeUnit.SECONDS));

        assertTrue(window.failure.get().contains("could not start"), window.failure.get());
    }

    @Test
    void aRunningInstanceThatNeverAnswersIsReported() throws Exception {
        SingleInstance stuck = ((SingleInstance.Acquired) SingleInstance.acquire(dir)).instance();
        try (stuck) {
            stuck.publish(URI.create("http://127.0.0.1:1/?token=stuck"));
            Files.writeString(dir.resolve("settings.properties"), "ui.language=fr");
            Duration patience = Duration.ofMillis(300);

            CompletableFuture<Integer> app = launch(new DesktopApp(dir, 0, out(), around(uri -> true), window, patience));
            assertEquals(1, app.get(20, TimeUnit.SECONDS));
            assertTrue(window.failure.get().contains("ne répond pas"), window.failure.get());

            DesktopApp inBrowser = new DesktopApp(dir, 0, out(), around(uri -> true), WindowToolkit.NONE, patience);
            assertTrue(assertThrows(IOException.class, inBrowser::run).getMessage().contains("ne répond pas"));
        }
    }

    @Test
    void stoppingFromOutsideClosesEverythingFirst() throws Exception {
        DesktopApp desktopApp = app(window);
        CompletableFuture<Integer> app = launch(desktopApp);
        window.awaitPage();

        desktopApp.stop();

        assertFalse(Files.exists(dir.resolve("instance.url")), "closed by the time stop() returns");
        assertEquals(0, app.get(20, TimeUnit.SECONDS));
        assertEquals(0, window.closeRequests.get(), "nobody is asked");
    }

    @Test
    void stoppingDoesNotWaitForADialogThatIsStillOpen() throws Exception {
        window.dialog = new CountDownLatch(1);
        DesktopApp desktopApp = app(window);
        CompletableFuture<Integer> app = launch(desktopApp);
        window.awaitPage();

        CompletableFuture<Void> stopped = CompletableFuture.runAsync(desktopApp::stop);

        stopped.get(5, TimeUnit.SECONDS);
        assertFalse(Files.exists(dir.resolve("instance.url")), "the data is safe, so the process may end");
        assertFalse(app.isDone());
        window.dialog.countDown();
        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    @Test
    void stoppingBeforeTheWindowIsOpenIsNotForgotten() throws Exception {
        CountDownLatch opening = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        DesktopApp desktopApp = app(h -> {
            opening.countDown();
            awaitQuietly(stopped);
            return window.open(h);
        });
        CompletableFuture<Integer> app = launch(desktopApp);
        opening.await();
        Thread stopper = Thread.ofPlatform().start(desktopApp::stop);
        while (stopper.getState() != Thread.State.TIMED_WAITING) {
            Thread.sleep(5);
        }
        stopped.countDown();

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    @Test
    void closingTheWindowDuringTheStartEndsTheAppCleanly() throws Exception {
        CompletableFuture<Integer> app = launch(app(h -> {
            Optional<AppWindow> opened = window.open(h);
            window.close(); // before the UI is there
            return opened;
        }));

        assertEquals(0, app.get(20, TimeUnit.SECONDS));

        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("start")) {
                thread.join();
            }
        }
        assertFalse(window.page.isDone(), "nothing starts any more");
        assertFalse(Files.exists(dir.resolve("instance.url")));
        assertInstanceOf(SingleInstance.Acquired.class, SingleInstance.acquire(dir));
    }

    // ─── In the browser ──────────────────────────────────────────────────────────

    @Test
    void whereNoWindowCanBeOpenedTheUiOpensInTheBrowser() throws Exception {
        CompletableFuture<Integer> app = launch(app(WindowToolkit.NONE));
        URI page = browser.get(20, TimeUnit.SECONDS);
        String secret = Files.readAllLines(dir.resolve("instance.url")).get(1);
        assertFalse(page.toString().contains(secret), "the browser only gets a link that works once");

        assertEquals(0, app(WindowToolkit.NONE).run(), "a second launch opens the running session again");
        assertTrue(console().contains("already running"), console());

        assertEquals(202, post(page, "/api/shutdown", "{}").statusCode());
        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    @Test
    void whenNoBrowserOpensTheLinkIsPrinted() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CompletableFuture<Integer> app = launch(new DesktopApp(dir, 0, out(), around(uri -> {
            asked.countDown();
            return false;
        }), WindowToolkit.NONE));
        asked.await();
        while (!console().contains("?token=")) {
            Thread.sleep(10);
        }

        URI page = URI.create(console().lines().filter(l -> l.contains("?token=")).findFirst().orElseThrow().replaceFirst(".*http", "http"));
        post(page, "/api/shutdown", "{}");
        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    @Test
    void aWindowlessInstanceIsReopenedInTheBrowser() throws Exception {
        launch(app(WindowToolkit.NONE));
        URI page = browser.get(20, TimeUnit.SECONDS);
        CompletableFuture<URI> reopened = new CompletableFuture<>();

        assertEquals(0, new DesktopApp(dir, 0, out(), around(reopened::complete), h -> fail("the running instance has no window")).run());

        assertNotEquals(page, reopened.get(), "the first link may have been used already");
        assertEquals(202, post(reopened.get(), "/api/shutdown", "{}").statusCode());
    }

    @Test
    void stoppingEndsTheBrowserVersionToo() throws Exception {
        DesktopApp desktopApp = app(WindowToolkit.NONE);
        CompletableFuture<Integer> app = launch(desktopApp);
        browser.get(20, TimeUnit.SECONDS);

        desktopApp.stop();

        assertEquals(0, app.get(20, TimeUnit.SECONDS));
    }

    // ─── helpers ─────────────────────────────────────────────────────────────────

    private static void pause() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private CompletableFuture<Integer> launchInWindow() {
        return launch(app(window));
    }

    private DesktopApp app(WindowToolkit toolkit) {
        return new DesktopApp(dir, 0, out(), around(uri -> {
            browser.complete(uri);
            return true;
        }), toolkit);
    }

    /** What the app finds around it here: nothing real. */
    private DesktopApp.Surroundings around(Predicate<URI> openBrowser) {
        return new DesktopApp.Surroundings(Optional.of(keychain), openBrowser,
            Optional.of(new Edition(new Version(2, 3, 0, true), () -> {
                looks.incrementAndGet();
                return github.latest();
            })));
    }

    private CompletableFuture<Integer> launch(DesktopApp app) {
        CompletableFuture<Integer> result = new CompletableFuture<>();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                result.complete(app.run());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        apps.add(result);
        return result;
    }

    private PrintStream out() {
        return new PrintStream(console, true, StandardCharsets.UTF_8);
    }

    private String console() {
        return console.toString(StandardCharsets.UTF_8);
    }

    private HttpResponse<String> get(URI uri) throws Exception {
        return http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(URI link, String path, String body) throws Exception {
        return send(link, "POST", path, body);
    }

    private HttpResponse<String> send(URI link, String method, String path, String body) throws Exception {
        get(link); // signs in
        return http.send(HttpRequest.newBuilder(link.resolve(path)).header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
