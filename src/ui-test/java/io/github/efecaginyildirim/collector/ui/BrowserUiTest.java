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
        List<Request> cutOff = new ArrayList<>();
        page.route("**/api/settings", open::add);
        page.onRequestFailed(cutOff::add);
        page.clock().install();
        open("Settings");
        page.waitForCondition(() -> !open.isEmpty()); // the page is waiting for an answer

        button("Quit app").click();
        assertThat(page.getByText("The app has stopped. You can close this tab.")).isVisible();
        assertTrue(quit.await(5, TimeUnit.SECONDS));
        page.waitForCondition(() -> !cutOff.isEmpty()); // which can no longer change the page
        server.close();
        page.setViewportSize(900, 700);
        page.clock().runFor(60_000);

        assertThat(page.getByRole(AriaRole.ALERT)).isHidden();
        assertThat(page.getByRole(AriaRole.TAB)).hasCount(0); // they would lead nowhere
    }

    @Test
    void anAppThatStoppedIsReported() {
        page.navigate(server.newLink().toString());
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
    void theAppsLinkWorksOnlyOnce() {
        String link = server.newLink().toString();
        page.navigate(link);
        assertThat(page.getByText("No data yet. Collect once to fetch the history")).isVisible();

        page.navigate(link); // from the browser's history, for example; it is still signed in
        assertThat(page.getByText("No data yet. Collect once to fetch the history")).isVisible();

        page.context().clearCookies(); // like another browser
        page.navigate(link);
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
