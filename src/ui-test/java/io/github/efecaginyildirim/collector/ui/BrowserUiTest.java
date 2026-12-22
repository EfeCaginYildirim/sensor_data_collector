package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Request;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/** What only happens in a browser: there, the page can outlive the app or be opened without its link. */
class BrowserUiTest extends AbstractUiTest {

    @Test
    void quittingStopsTheAppAndSaysThatTheTabCanBeClosed() throws Exception {
        List<Route> open = new ArrayList<>();
        List<Request> failed = new ArrayList<>();
        page.onRequestFailed(failed::add);
        page.clock().install();
        open("Settings");
        page.route("**/api/status", open::add);
        page.clock().runFor(1_000);
        page.waitForCondition(() -> !open.isEmpty()); // the page is waiting for an answer

        button("Quit app").click();
        assertThat(page.getByText("The app has stopped. You can close this tab.")).isVisible();
        assertTrue(quit.await(5, TimeUnit.SECONDS));
        server.close();
        open.get(0).resume(); // which it will never get
        page.waitForCondition(() -> !failed.isEmpty());
        page.setViewportSize(900, 700);
        page.clock().runFor(60_000);

        assertThat(page.getByRole(AriaRole.ALERT)).isHidden();
        assertThat(page.getByRole(AriaRole.TAB)).hasCount(0); // they would lead nowhere
        expectFailedRequests();
    }

    @Test
    void anAppThatStoppedIsReported() {
        page.navigate(server.launchUri().toString());
        assertThat(page.getByText("No data yet. Collect once to fetch the history")).isVisible();
        page.evaluate("() => dispatchEvent(new Event('beforeunload'))"); // the user begins to leave, but stays
        server.close();
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("The app is not running. Start it again to continue.");
        expectFailedRequests();
    }

    @Test
    void aPageOpenedWithoutTheAppsLinkSaysWhatToDo() {
        page.navigate(server.baseUri().toString());
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("This window is not signed in. Close it and start the app again; it opens a signed-in window.");
        expectFailedRequests();
    }

    @Test
    void anUnknownAddressShowsTheMonitors() {
        open("Settings");
        page.navigate(server.baseUri() + "#nowhere");
        assertThat(page.getByRole(AriaRole.TABPANEL)).hasCount(1);
        assertThat(tab("Monitors")).hasAttribute("aria-selected", "true");
    }
}
