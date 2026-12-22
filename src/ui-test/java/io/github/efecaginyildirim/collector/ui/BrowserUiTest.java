package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/** What only happens in a browser: there, the page can outlive the app or be opened without its link. */
class BrowserUiTest extends AbstractUiTest {

    @Test
    void anAppThatStoppedIsReported() {
        page.navigate(server.launchUri().toString());
        assertThat(page.getByText("No data yet. Collect once to fetch the history")).isVisible();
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
}
