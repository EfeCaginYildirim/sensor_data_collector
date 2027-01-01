package io.github.efecaginyildirim.collector.window;

import io.github.efecaginyildirim.collector.window.WindowToolkit.Host;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.LocationListener;
import org.eclipse.swt.browser.ProgressListener;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.KeyListener;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageDataProvider;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.ToolTip;
import org.eclipse.swt.widgets.Tray;
import org.eclipse.swt.widgets.TrayItem;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * The app's window: a native frame around the web view that comes with the operating system (WebKit
 * on macOS, WebView2 on Windows, WebKitGTK on Linux), so the app does not have to bring a browser of
 * its own.
 *
 * <p>SWT widgets may only be used on the thread that created them. Everything other threads ask for
 * goes through {@link #later(Runnable)}.
 */
final class SwtWindow implements AppWindow {

    private static final String NAME = "Sensor Data Collector";
    private static final String WEBVIEW2_DOWNLOAD = "https://developer.microsoft.com/microsoft-edge/webview2/";
    private static final String EMPTY_PAGE = "about:blank";
    private static final boolean MACOS = SWT.getPlatform().equals("cocoa");
    private static final boolean WINDOWS = SWT.getPlatform().equals("win32");
    private static final boolean LINUX = SWT.getPlatform().equals("gtk");
    private static final System.Logger LOG = System.getLogger(SwtWindow.class.getName());

    private final Host host;
    private final Display display;
    private final Shell shell;
    private final Browser browser;
    private volatile URI page = URI.create(EMPTY_PAGE);
    private WindowPlace place;
    private Menu iconMenu;
    private int openDialogs;
    private boolean loaded; // whether it shows the page now
    private boolean worked; // whether it has ever shown the page
    private boolean leavingFullScreen; // to go into the background after that
    private TrayItem icon; // in the menu bar or next to the clock, only while the app is in the background
    private volatile boolean inBackground;
    private boolean explained; // whether the icon has said that the app is still running
    private boolean ownColors; // whether the app has ever asked for light or dark

    private SwtWindow(Display display, Host host) {
        this.display = display;
        this.host = host;
        display.setRuntimeExceptionHandler(e -> LOG.log(System.Logger.Level.ERROR, "the window could not handle an event", e));

        if (WINDOWS) { // where a web view does not ask the system, and can only be told before there is one
            display.setDarkThemePreferred(Display.isSystemDarkTheme());
        }
        shell = new Shell(display, SWT.SHELL_TRIM);
        shell.setText(NAME);
        shell.setLayout(new FillLayout());
        shell.setMinimumSize(640, 480);
        useColors();
        place = WindowPlace.load(host.placeFile())
            .map(saved -> saved.on(Arrays.stream(display.getMonitors()).map(Monitor::getClientArea).toList()))
            .orElseGet(() -> WindowPlace.initial(display.getPrimaryMonitor().getClientArea()));
        shell.setBounds(place.bounds());
        if (place.maximized()) {
            shell.setMaximized(true);
            if (LINUX) { // once more when it is open, because GNOME under X11 does not listen before
                later(() -> shell.setMaximized(true));
            }
        }
        // once it rests: some window managers tell the new place before they tell that the window is maximized
        Runnable remember = this::rememberPlace;
        shell.addListener(SWT.Move, e -> display.timerExec(200, remember));
        shell.addListener(SWT.Resize, e -> display.timerExec(200, remember));
        if (!MACOS) { // there the icon comes from the app bundle
            setIcons();
        }
        shell.addListener(SWT.Close, this::closeButton);
        display.addListener(SWT.Close, this::quitBySystem);
        if (MACOS) { // a click on the icon in the Dock; elsewhere, already a click on the other icon could count
            display.addListener(SWT.Activate, e -> comeBack(""));
        }
        Listener inUse = e -> inBackground = icon != null;
        shell.addListener(SWT.Activate, inUse);
        shell.addListener(SWT.Deiconify, inUse);
        Runnable translateMenus = createMenus(); // before the window opens: macOS takes them over when it becomes active
        if (LINUX) { // where the web view may be missing, and no window should flash up before the browser takes over
            browser = createBrowser();
            shell.open();
        } else { // the window first: the web view takes a moment
            shell.open();
            browser = createBrowser();
        }
        browser.setVisible(false); // it is white until it has a page
        browser.addLocationListener(LocationListener.changingAdapter(e -> e.doit = belongsToApp(page, e.location)));
        browser.addOpenWindowListener(e -> e.required = true); // and no browser to open it in: there are no pop-ups
        if (MACOS || LINUX) { // WebView2 has these keys itself
            browser.addKeyListener(KeyListener.keyPressedAdapter(this::undoOrRedo));
        }
        browser.addProgressListener(ProgressListener.completedAdapter(e -> {
            if (!loaded && !browser.getUrl().equals(EMPTY_PAGE)) {
                loaded = true;
                worked = true;
                browser.setVisible(true);
                browser.setFocus();
            }
            translateMenus.run(); // a new language reloads the page
        }));
        shell.layout();
    }

    /** See {@link WindowToolkit#open}. */
    static Optional<AppWindow> open(Host host) {
        System.setProperty("org.eclipse.swt.browser.EdgeDataDir", host.webViewFolder().toString());
        System.setProperty("org.eclipse.swt.browser.Edge.allowSingleSignOnUsingOSPrimaryAccount", "false");
        System.setProperty("org.eclipse.swt.browser.DisableWebViewUnavailableDialog", "true");
        System.setProperty("org.eclipse.swt.internal.win32.Edge.timeout", "60000"); // SWT's 5 s are short for a first start
        try {
            if (MACOS) { // on Windows a name would only separate the window from the app's icon in the taskbar
                Display.setAppName(NAME);
            } else if (LINUX) { // the name of the entry in the menu, where the desktop finds the window's icon
                Display.setAppName("sensor-data-collector"); // the first call to load GTK, which may be missing
            }
            return Optional.of(new SwtWindow(new Display(), host));
        } catch (SWTError | SWTException | LinkageError e) {
            if (!LINUX) { // the others bring everything a window needs
                throw e;
            }
            LOG.log(System.Logger.Level.WARNING, "The app opens in the browser, because its own window needs a screen, GTK 3 and "
                + "WebKitGTK: " + e.getMessage());
            return Optional.empty();
        }
    }

    private Browser createBrowser() {
        try {
            return new Browser(shell, SWT.NONE);
        } catch (SWTError | SWTException e) {
            if (LINUX) { // the browser takes over
                display.dispose();
                throw e;
            }
            boolean missing = e instanceof SWTError error && error.code == SWT.ERROR_NOT_IMPLEMENTED;
            if (!missing) {
                showError(text(WindowText.WEB_VIEW_FAILED, e.getMessage()));
            } else if (ask(WindowText.NO_WEB_VIEW, WindowText.DOWNLOAD, WindowText.CLOSE)) {
                Program.launch(WEBVIEW2_DOWNLOAD);
            }
            display.dispose();
            throw new IllegalStateException("the system's web view cannot be used: " + e.getMessage(), e);
        }
    }

    // ─── What the app asks for, from any thread ──────────────────────────────────

    @Override
    public void show(URI link) {
        page = link;
        later(() -> browser.setUrl(link.toString()));
    }

    @Override
    public void runUntilClosed() {
        while (!shell.isDisposed()) {
            try {
                if (!display.readAndDispatch()) {
                    display.sleep();
                }
            } catch (RuntimeException | SWTError e) { // from WebView2, which goes on starting after its constructor
                LOG.log(System.Logger.Level.ERROR, "the web view failed", e);
                if (!worked) {
                    fail(text(WindowText.WEB_VIEW_FAILED, e.getMessage()));
                }
            }
        }
        display.dispose();
    }

    @Override
    public void colorsChanged() {
        later(this::useColors);
    }

    @Override
    public void toFront() {
        later(() -> {
            comeBack("");
            leavingFullScreen = false;
            inBackground = false;
            shell.setMinimized(false);
            shell.forceActive();
        });
    }

    @Override
    public boolean inBackground() {
        return inBackground;
    }

    @Override
    public void openInBrowser(URI address) {
        later(() -> {
            if (!Program.launch(address.toString())) {
                LOG.log(System.Logger.Level.WARNING, "the system did not open {0} in a browser", address);
            }
        });
    }

    @Override
    public Optional<Path> chooseSaveFile(String suggestedName) {
        CompletableFuture<Optional<Path>> answer = new CompletableFuture<>();
        boolean asked = later(() -> {
            try {
                answer.complete(saveDialog(suggestedName));
            } catch (RuntimeException e) {
                answer.completeExceptionally(e);
            }
        });
        try {
            return asked ? answer.get() : Optional.empty();
        } catch (InterruptedException e) { // the app is closing
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException e) {
            throw new IllegalStateException("the save dialog failed", e.getCause());
        }
    }

    @Override
    public void requestClose() {
        later(this::quit);
    }

    @Override
    public void close() {
        later(this::closeNow);
    }

    @Override
    public void fail(String message) {
        later(() -> {
            showError(message);
            closeNow();
        });
    }

    /** Runs an action on the window's thread, unless the window is closed by then. @return whether it could be passed on */
    private boolean later(Runnable action) {
        try {
            display.asyncExec(() -> {
                if (!shell.isDisposed()) {
                    action.run();
                }
            });
            return true;
        } catch (SWTException e) { // the display is gone, and the window with it
            return false;
        }
    }

    /**
     * Gives the frame the user's colours. A Mac app that has never asked for colours follows the system, even
     * when that turns dark in the evening, so this only asks for them once the user has.
     */
    private void useColors() {
        String colors = host.colors();
        ownColors |= !colors.equals("system");
        boolean dark = dark();
        shell.setBackground(paper(dark));
        if (WINDOWS) {
            shell.setDarkThemePreferred(dark);
        } else if (ownColors) {
            display.setDarkThemePreferred(dark);
        }
    }

    private boolean dark() {
        String colors = host.colors();
        return colors.equals("system") ? Display.isSystemDarkTheme() : colors.equals("dark");
    }

    /** @return the page's paper */
    private static Color paper(boolean dark) {
        return dark ? new Color(0x13, 0x1a, 0x16) : new Color(0xfc, 0xfd, 0xfb);
    }

    // ─── Closing ─────────────────────────────────────────────────────────────────

    /** The window's close button, Cmd+W or Alt+F4. */
    private void closeButton(Event event) {
        boolean goesOn = !page.equals(URI.create(EMPTY_PAGE)) && host.background().isPresent();
        Tray tray = LINUX ? null : display.getSystemTray(); // SWT's icons for Linux are invisible under Wayland
        event.doit = false;
        switch (onClose(goesOn, openDialogs > 0, tray != null, shell.getFullScreen(), inBackground)) {
            case STAY -> { }
            case HIDE -> goIntoBackground(tray);
            case LEAVE_FULL_SCREEN -> {
                leavingFullScreen = true;
                shell.setFullScreen(false);
                display.timerExec(1000, () -> {
                    if (leavingFullScreen && !shell.isDisposed() && icon == null) {
                        goIntoBackground(tray);
                    }
                });
            }
            case MINIMIZE -> {
                shell.setMinimized(true);
                inBackground = true;
            }
            case QUIT -> {
                event.doit = mayClose();
                if (event.doit) {
                    closeNow();
                }
            }
        }
    }

    /** "Quit" in the page or in the menu of the icon. */
    private void quit() {
        if (mayClose()) {
            closeNow();
        }
    }

    /** Cmd+Q, "Quit" in the Dock, and the end of the user's session, which on Windows is not held up by a question. */
    private void quitBySystem(Event event) {
        event.doit = !MACOS || mayClose();
        if (event.doit) {
            closeNow();
        }
    }

    /** Not under an open dialog, which would then wait for ever; the Mac's menus still work while one is open. */
    private boolean mayClose() {
        if (openDialogs > 0) {
            return false;
        }
        if (!host.collecting()) {
            return true;
        }
        leavingFullScreen = false;
        comeBack(""); // without its window, the question could be behind those of other apps
        return ask(WindowText.QUIT_WHILE_COLLECTING, WindowText.QUIT, WindowText.CANCEL);
    }

    private void closeNow() {
        if (shell.isDisposed()) { // closed from outside while a dialog was open
            return;
        }
        rememberPlace();
        removeIcon();
        shell.setVisible(false); // at once, even if the database takes a moment to close
        savePlace();
        try {
            host.closing();
        } finally {
            shell.dispose();
        }
    }

    // ─── Going on in the background ──────────────────────────────────────────────

    private void goIntoBackground(Tray tray) {
        leavingFullScreen = false;
        rememberPlace();
        savePlace();
        icon = new TrayItem(tray, SWT.NONE);
        inBackground = true;
        shell.setVisible(false);
        loaded = false;
        browser.setVisible(false);
        browser.setUrl(EMPTY_PAGE); // the page would go on asking for news every second
        Image image = new Image(display, (ImageDataProvider) SwtWindow::iconFor);
        icon.addDisposeListener(e -> image.dispose());
        icon.setImage(image);
        icon.setToolTipText(NAME);
        icon.addListener(SWT.MenuDetect, e -> showIconMenu());
        if (WINDOWS) { // on the Mac, every click opens the menu
            icon.addListener(SWT.Selection, e -> comeBack(""));
        }
        if (!explained) {
            explained = true;
            display.timerExec(500, this::explainIcon); // macOS needs a moment to find a place for the icon
        }
    }

    private void explainIcon() {
        if (icon == null) { // the window is back already
            return;
        }
        if (WINDOWS) {
            ToolTip message = new ToolTip(shell, SWT.BALLOON | SWT.ICON_INFORMATION);
            message.setText(NAME);
            message.setMessage(text(WindowText.STILL_RUNNING));
            icon.addDisposeListener(e -> message.dispose());
            icon.setToolTip(message);
            message.setVisible(true);
        } else { // SWT's own message on the Mac is white on light grey if the system is dark
            showMessage(text(WindowText.STILL_RUNNING));
        }
    }

    /** Says something in the corner below the menu bar for some seconds, without taking the keyboard away from anybody. */
    private void showMessage(String text) {
        Shell message = new Shell(display, SWT.NO_TRIM | SWT.ON_TOP | SWT.NO_FOCUS);
        FillLayout margins = new FillLayout();
        margins.marginWidth = 16;
        margins.marginHeight = 12;
        message.setLayout(margins);
        Label label = new Label(message, SWT.WRAP);
        label.setText(text);
        boolean dark = dark();
        for (Control part : List.of(message, label)) {
            part.setBackground(paper(dark));
            part.setForeground(dark ? new Color(0xe6, 0xec, 0xe7) : new Color(0x1c, 0x2a, 0x31));
            part.addListener(SWT.MouseDown, e -> later(message::dispose));
        }
        Point size = message.computeSize(320, SWT.DEFAULT);
        size.x += 24; // some Macs break the lines a little earlier than SWT expects, and the last one would be cut off
        Rectangle screen = display.getPrimaryMonitor().getClientArea();
        message.setBounds(screen.x + screen.width - size.x - 12, screen.y + 12, size.x, size.y);
        message.setVisible(true);
        icon.addDisposeListener(e -> message.dispose());
        display.timerExec(10_000, message::dispose);
    }

    /** A new menu every time, because the times and the language in it change. */
    private void showIconMenu() {
        if (iconMenu != null) {
            iconMenu.dispose();
        }
        iconMenu = new Menu(shell, SWT.POP_UP);
        host.background().ifPresent(background -> {
            notice(background.next(host.language(), ZonedDateTime.now()));
            background.last(host.language()).ifPresent(this::notice);
            new MenuItem(iconMenu, SWT.SEPARATOR);
        });
        command(WindowText.OPEN_APP, () -> comeBack(""));
        command(WindowText.QUIT_APP, this::quit);
        iconMenu.setVisible(true);
    }

    private void notice(String text) {
        MenuItem item = new MenuItem(iconMenu, SWT.PUSH);
        item.setText(text);
        item.setEnabled(false);
    }

    private void command(WindowText text, Runnable action) {
        MenuItem item = new MenuItem(iconMenu, SWT.PUSH);
        item.setText(text(text, NAME));
        item.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> later(action))); // once the menu is closed
    }

    /** Opens the window again if the icon stands for it. @param place where on the page, such as {@code #settings} */
    private void comeBack(String place) {
        if (icon == null || shell.isDisposed()) {
            return;
        }
        removeIcon();
        inBackground = false;
        page = host.newLink();
        browser.setUrl(page + place);
        shell.setVisible(true);
        shell.setMinimized(false); // on Windows, one can close a minimized window from the taskbar
        shell.forceActive();
    }

    private void removeIcon() {
        if (icon != null) {
            icon.dispose();
            icon = null;
        }
    }

    /** The app's icon in the size for the menu bar or the taskbar, on a screen with that scale in percent. */
    private static ImageData iconFor(int zoom) {
        int size = (MACOS ? 18 : 16) * zoom / 100;
        return Arrays.stream(iconSizes("/ui/icon.ico")).min(Comparator.comparingInt(data -> Math.abs(data.width - size)))
            .orElseThrow().scaledTo(size, size);
    }

    // ─── Size and place ──────────────────────────────────────────────────────────

    /** Follows the window, because one that fills the screen does not tell where it was before. */
    private void rememberPlace() {
        if (shell.isDisposed() || icon != null || shell.getMinimized() || shell.getFullScreen()) {
            return;
        }
        if (!MACOS && shell.getMaximized()) { // on the Mac that is just one more size, which the green button toggles
            Rectangle screen = shell.getMonitor().getClientArea(); // not always the one it was on before
            place = new WindowPlace(place.bounds(), true).on(List.of(screen));
        } else {
            place = new WindowPlace(shell.getBounds(), false);
        }
    }

    private void savePlace() {
        try {
            place.save(host.placeFile());
        } catch (IOException e) { // the window opens where it did the last time
            LOG.log(System.Logger.Level.WARNING, "the place of the window could not be saved", e);
        }
    }

    // ─── Dialogs, menus, icon ────────────────────────────────────────────────────

    /** @return whether the user chose {@code yes} */
    private boolean ask(WindowText question, WindowText yes, WindowText no) {
        MessageBox box = new MessageBox(shell, SWT.ICON_WARNING | SWT.OK | SWT.CANCEL);
        box.setText(NAME);
        box.setMessage(text(question));
        box.setButtonLabels(Map.of(SWT.OK, text(yes), SWT.CANCEL, text(no)));
        return inDialog(box::open) == SWT.OK;
    }

    private void showError(String message) {
        MessageBox box = new MessageBox(shell, SWT.ICON_ERROR | SWT.OK);
        box.setText(NAME);
        box.setMessage(message);
        box.setButtonLabels(Map.of(SWT.OK, text(WindowText.CLOSE)));
        inDialog(box::open);
    }

    private <T> T inDialog(Supplier<T> dialog) {
        openDialogs++;
        try {
            return dialog.get();
        } finally {
            openDialogs--;
        }
    }

    private Optional<Path> saveDialog(String suggestedName) {
        FileDialog dialog = new FileDialog(shell, SWT.SAVE | SWT.SHEET);
        dialog.setText(text(WindowText.SAVE_DATASET));
        dialog.setFileName(suggestedName);
        dialog.setFilterPath(null); // where the system thinks best; SWT's own default is "This PC", where nothing can be saved
        dialog.setFilterExtensions("*.csv");
        dialog.setFilterNames(text(WindowText.CSV_FILES));
        dialog.setOverwrite(true); // ask before replacing a file
        return Optional.ofNullable(inDialog(dialog::open)).map(Path::of);
    }

    /**
     * macOS has a menu bar outside the window, and expects at least these commands there. Windows needs none.
     *
     * @return puts the menus into the user's current language
     */
    private Runnable createMenus() {
        Menu bar = display.getMenuBar();
        Menu app = display.getSystemMenu();
        if (bar == null || app == null) {
            return () -> { };
        }
        MenuItem windowItem = new MenuItem(bar, SWT.CASCADE);
        Menu window = new Menu(windowItem);
        windowItem.setMenu(window);
        MenuItem minimize = menuItem(window, 'M', () -> shell.setMinimized(true));
        MenuItem close = menuItem(window, 'W', shell::close);

        Runnable translate = () -> {
            for (MenuItem item : app.getItems()) {
                appMenuText(item.getID()).ifPresent(t -> item.setText(text(t, NAME)));
            }
            windowItem.setText(text(WindowText.WINDOW));
            minimize.setText(text(WindowText.MINIMIZE));
            close.setText(text(WindowText.CLOSE));
        };
        translate.run();
        for (MenuItem item : app.getItems()) {
            switch (item.getID()) {
                case SWT.ID_ABOUT -> item.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> about()));
                case SWT.ID_PREFERENCES -> item.addSelectionListener(SelectionListener.widgetSelectedAdapter(
                    e -> {
                        if (icon == null) {
                            browser.execute("location.hash = 'settings'");
                        } else {
                            comeBack("#settings");
                        }
                    }));
                default -> { }
            }
        }
        return translate;
    }

    /** Cmd+Z and Shift+Cmd+Z, on Linux with Ctrl: WebKit leaves these keys to the app around it. */
    private void undoOrRedo(KeyEvent event) {
        if (event.keyCode == 'z' && (event.stateMask & ~SWT.SHIFT) == SWT.MOD1) {
            String command = event.stateMask == SWT.MOD1 ? "undo" : "redo";
            event.doit = false;
            later(() -> browser.execute("document.execCommand('" + command + "')"));
        }
    }

    private static MenuItem menuItem(Menu menu, char key, Runnable action) {
        MenuItem item = new MenuItem(menu, SWT.PUSH);
        item.setAccelerator(SWT.MOD1 + key);
        item.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> action.run()));
        return item;
    }

    private static Optional<WindowText> appMenuText(int id) {
        return Optional.ofNullable(switch (id) {
            case SWT.ID_ABOUT -> WindowText.ABOUT;
            case SWT.ID_PREFERENCES -> WindowText.SETTINGS;
            case SWT.ID_HIDE -> WindowText.HIDE;
            case SWT.ID_HIDE_OTHERS -> WindowText.HIDE_OTHERS;
            case SWT.ID_SHOW_ALL -> WindowText.SHOW_ALL;
            case SWT.ID_QUIT -> WindowText.QUIT_APP;
            default -> null;
        });
    }

    private void about() {
        MessageBox box = new MessageBox(shell, SWT.ICON_INFORMATION | SWT.OK);
        box.setText(NAME);
        box.setMessage(text(WindowText.ABOUT_TEXT, NAME,
            Objects.requireNonNullElse(getClass().getPackage().getImplementationVersion(), "dev")));
        inDialog(box::open);
    }

    private void setIcons() {
        String file = LINUX ? "/ui/icon.png" : "/ui/icon.ico"; // GTK reads no .ico with PNG pictures before Ubuntu 26.04
        Image[] sizes = Arrays.stream(iconSizes(file)).map(data -> new Image(display, data)).toArray(Image[]::new);
        shell.setImages(sizes);
        shell.addDisposeListener(e -> Arrays.stream(sizes).forEach(Image::dispose));
    }

    private static ImageData[] iconSizes(String file) {
        try (InputStream in = SwtWindow.class.getResourceAsStream(file)) {
            return new ImageLoader().load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String text(WindowText text, Object... args) {
        return text.in(host.language(), args);
    }

    // ─── Rules that need no screen ───────────────────────────────────────────────

    /** What closing the window leads to. */
    enum OnClose {
        /** Nothing: a dialog is open, or the window is closed already. */
        STAY,
        /** The app goes on with its icon. */
        HIDE,
        /** The same, but first it leaves the full screen, because macOS would keep an empty one. */
        LEAVE_FULL_SCREEN,
        /** The app goes on in the dock or the taskbar. */
        MINIMIZE,
        /** The app ends. */
        QUIT
    }

    /**
     * @param goesOn       whether the user wants the daily collection to go on
     * @param dialog       whether a dialog is open, which would then wait for ever
     * @param icons        whether the system has a place for the app's icon
     * @param fullScreen   whether the window fills the screen
     * @param inBackground whether the app goes on without its window already
     * @return what the close button does
     */
    static OnClose onClose(boolean goesOn, boolean dialog, boolean icons, boolean fullScreen, boolean inBackground) {
        if (dialog) {
            return OnClose.STAY;
        }
        if (!goesOn) {
            return OnClose.QUIT;
        }
        if (!icons) { // closed once more, from the dock or the taskbar: then the user means it
            return inBackground ? OnClose.QUIT : OnClose.MINIMIZE;
        }
        return inBackground ? OnClose.STAY : fullScreen ? OnClose.LEAVE_FULL_SCREEN : OnClose.HIDE;
    }

    /** @return whether a link leads to the app's own server; the window shows nothing else */
    static boolean belongsToApp(URI page, String location) {
        if (location.equals(EMPTY_PAGE)) {
            return true;
        }
        try {
            URI target = URI.create(location);
            return page.getScheme().equals(target.getScheme()) && Objects.equals(page.getRawAuthority(), target.getRawAuthority());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
