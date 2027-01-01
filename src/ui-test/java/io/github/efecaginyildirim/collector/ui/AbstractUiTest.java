package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.SelectOption;
import io.github.efecaginyildirim.collector.credential.CredentialStore;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.update.Edition;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.update.Version;
import io.github.efecaginyildirim.collector.window.AppWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Opens the page of a real app, with a data folder of its own, in the engine that shows it to users:
 * WebKit is the one of the window on macOS, Chromium the one on Windows. A test fails if the page
 * reports an error in the console, such as an uncaught exception or something the CSP refused.
 */
abstract class AbstractUiTest {

    /** Started once for all test classes; it ends with this JVM. */
    private static final class Engine {
        static final Browser BROWSER = launch(System.getProperty("ui.browser", "webkit"));

        private static Browser launch(String name) {
            PlaywrightAssertions.setDefaultAssertionTimeout(10_000);
            Playwright playwright = Playwright.create();
            return switch (name) {
                case "webkit" -> playwright.webkit().launch();
                case "chromium" -> playwright.chromium().launch();
                default -> throw new IllegalArgumentException("ui.browser must be webkit or chromium, not " + name);
            };
        }
    }

    static final String DISK_FULL = "Something went wrong, and this page may not be up to date: "
        + "IllegalStateException: the disk is full. Details are in the log files.";

    @TempDir
    Path dir;
    CollectorService service;
    UiServer server;
    Optional<UpdateCheck> updates = Optional.empty();
    Page page;
    final CountDownLatch quit = new CountDownLatch(1);
    final List<String> errors = new ArrayList<>();

    @RegisterExtension
    final AfterTestExecutionCallback afterTheTest = test -> {
        List<String> reported = List.copyOf(errors); // before the picture, which adds one in WebKit
        if (test.getExecutionException().isPresent()) {
            String name = test.getRequiredTestClass().getSimpleName() + "." + test.getDisplayName().replace("()", "") + ".png";
            page.screenshot(new Page.ScreenshotOptions().setFullPage(true)
                .setPath(Path.of(System.getProperty("ui.failures"), name)));
        }
        assertEquals(List.of(), reported, "errors in the page");
    };

    @BeforeEach
    void start() throws Exception {
        service = new CollectorService(dir.resolve("app"), CollectorServiceTest.CLOCK, credentials());
        updates = updates();
        server = UiServer.start(service, updates, 0, quit::countDown, window());
        // a language that the app does not have, and a time zone in which its UTC times look different
        page = Engine.BROWSER.newPage(new Browser.NewPageOptions().setLocale("de-DE").setTimezoneId("Asia/Tokyo"));
        page.setDefaultTimeout(10_000);
        page.onPageError(errors::add);
        page.onConsoleMessage(message -> {
            if (message.type().equals("error") && !message.text().contains("status of 400")) { // a 400 is explained to the user
                errors.add(message.text());
            }
        });
    }

    @AfterEach
    void stop() {
        page.close();
        server.close();
        updates.ifPresent(UpdateCheck::close);
        service.close();
    }

    /** @return the app's window, for tests of the page inside it; by default the page is in a browser */
    Optional<AppWindow> window() {
        return Optional.empty();
    }

    /** @return the credential store of the system; by default there is none */
    Optional<CredentialStore> credentials() {
        return Optional.empty();
    }

    /** @return the look for new versions; by default the app does not know its own version */
    Optional<UpdateCheck> updates() throws IOException {
        return Optional.empty();
    }

    /** @return a look by version 2.3.0 that has already found 2.4.0, for {@link #updates()} */
    final Optional<UpdateCheck> aNewVersion() throws IOException {
        Path file = Files.writeString(dir.resolve("update.properties"), "latest=2.4.0\nlooked=" + CollectorServiceTest.NOW);
        service.wantUpdates(true);
        return Optional.of(new UpdateCheck(file, new Edition(new Version(2, 3, 0, true), () -> new Version(2, 4, 0, true)),
            CollectorServiceTest.CLOCK, service::updatesWanted));
    }

    /** Opens the page like the app does, with the link that signs it in. */
    void open(String tab) {
        page.navigate(server.newLink().toString());
        tab(tab).click();
    }

    /** Goes through the tabs of a page that has data, waiting on each until the server's answers are shown. */
    void onEveryTab(Consumer<String> check) {
        String[][] tabs = {{"monitors", ".more .pen"}, {"collect", "#collect-sheet .line", "#runs td"},
            {"data", "#data-sheet .pen", "#preview td"}, {"settings", "[name='ui.mode']:checked"}};
        for (String[] tab : tabs) {
            page.locator("#tab-" + tab[0]).click();
            for (String answer : List.of(tab).subList(1, tab.length)) {
                assertThat(page.locator(answer).first()).isVisible();
            }
            check.accept(tab[0]);
        }
    }

    /** For tests in which requests fail on purpose; browsers log each of them. */
    void expectFailedRequests() {
        errors.removeIf(error -> error.startsWith("Failed to load resource"));
    }

    /** Collects from the source in the settings; by default 90 days of six demo motors, always the same. */
    void collect() throws InterruptedException {
        assertEquals(CollectorService.StartResult.STARTED, service.startRun());
        CollectorServiceTest.awaitIdle(service);
    }

    /** From now on, the server has an unexpected error whenever the page asks for this; it says {@link #DISK_FULL}. */
    void breakRequests(String path) {
        page.route("**/api/" + path, route -> route.fulfill(new Route.FulfillOptions()
            .setStatus(500).setBody("{\"error\":\"IllegalStateException: the disk is full\"}")));
    }

    /** @return a vendor API with these monitors in plant 1, for the user "efe" with the password "secret" */
    static FakeMonitoringServer vendor(Integer... monitorIds) throws IOException {
        return FakeMonitoringServer.start(SyntheticFleet.create(1, List.of(monitorIds),
            SyntheticFleet.Options.defaults(42, CollectorServiceTest.NOW)), CollectorServiceTest.CLOCK, "efe", "secret");
    }

    void useVendor(FakeMonitoringServer vendor) {
        assertEquals(List.of(), service.updateSettings(Map.of("ui.mode", "api", "api.base-url", vendor.baseUri().toString(),
            "api.username", "efe", "api.password", "secret", "collection.plant-id", "1",
            "collection.monitor-ids", vendor.fleet().monitorIds().stream().map(String::valueOf).collect(Collectors.joining(",")),
            "collection.initial-start-date", "2025-05-01")));
    }

    /** Chooses the vendor API in the settings, once the page has received the saved ones. */
    void chooseVendorApi() {
        assertThat(page.locator("[name='ui.mode']:checked")).hasValue("demo");
        page.locator("[name='ui.mode'][value=api]").check();
    }

    /** The page looks for news every second: when it does so again, it has shown those of the last time. */
    void letThePageLook() {
        page.waitForResponse("**/api/status", () -> { });
    }

    /** Lets a request that the test held back continue, and returns when the page has dealt with the answer. */
    void answerLate(Route held) {
        assertNull(page.waitForResponse(held.request().url(), held::resume).finished());
        page.evaluate("() => fetch('/api/status').then(next => next.text())");
    }

    /** Marks a time range on the first strip of the Data tab, but does not let go of the mouse button yet. */
    void dragAcrossTheFirstStrip() {
        BoundingBox strip = page.locator("#data-sheet .track").first().boundingBox();
        page.mouse().move(strip.x + strip.width / 4, strip.y + strip.height / 2);
        page.mouse().down();
        page.mouse().move(strip.x + strip.width / 2, strip.y + strip.height / 2);
    }

    /** Opens a menu of the bar on the Data tab. */
    void openMenu(String name) {
        page.locator("#selection summary", new Page.LocatorOptions().setHasText(name)).click();
    }

    /** @return how much the Data tab would export, such as "2,172 rows, 9 columns" */
    Locator total() {
        return page.locator("#export-total");
    }

    Locator tab(String name) {
        return page.getByRole(AriaRole.TAB, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    Locator button(String name) {
        return page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    Locator field(String label) {
        return page.getByLabel(label, new Page.GetByLabelOptions().setExact(true));
    }

    void choose(String list, String option) {
        page.getByRole(AriaRole.COMBOBOX, new Page.GetByRoleOptions().setName(list).setExact(true))
            .selectOption(new SelectOption().setLabel(option));
    }
}
