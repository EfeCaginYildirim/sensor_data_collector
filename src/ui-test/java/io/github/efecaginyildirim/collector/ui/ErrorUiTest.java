package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Unexpected errors in the app: the page says so instead of doing nothing or passing off old numbers as new ones. */
class ErrorUiTest extends AbstractUiTest {

    @ParameterizedTest
    @CsvSource({"Monitors, monitors", "Monitors, forecasts", "Monitors, strips?*", "Collect, runs?*", "Collect, progress",
        "Collect, strips?*", "Data, monitors", "Data, presets",
        "Data, dataset/preview", "Data, dataset/strips", "Settings, settings"})
    void aTabThatCannotBeLoadedSaysSoUntilItIsOpenedAgain(String tab, String request) throws Exception {
        collect();
        open(tab);
        letThePageLook();

        breakRequests(request);
        tab(tab).click();
        assertThat(message()).hasText(DISK_FULL);

        page.unrouteAll();
        tab(tab).click();
        letThePageLook();
        assertThat(message()).isHidden();
        expectFailedRequests();
    }

    @Test
    void theStateOfTheMonitorsIsThereEvenWithoutTheForecasts() throws Exception {
        collect();
        breakRequests("forecasts");

        open("Monitors");

        assertThat(page.locator("#monitors-title")).hasText("2 of 6 monitors need attention");
        assertThat(message()).hasText(DISK_FULL);
        expectFailedRequests();
    }

    @Test
    void theMessageGoesByItselfWhenTheAppHasRecovered() {
        open("Settings");
        breakRequests("status"); // the page asks for it every second
        assertThat(message()).hasText(DISK_FULL);

        page.unrouteAll();
        assertThat(message()).isHidden();
        expectFailedRequests();
    }

    @Test
    void numbersThatCouldNotBeUpdatedAfterACollectionAreMarkedAsOld() throws Exception {
        open("Monitors");
        letThePageLook();
        breakRequests("monitors");
        collect();
        assertThat(message()).hasText(DISK_FULL);
        expectFailedRequests();
    }

    @Test
    void aCollectionThatCannotStartSaysWhy() {
        open("Monitors");
        breakRequests("runs");

        button("Collect now").click();

        assertThat(tab("Collect")).hasAttribute("aria-selected", "true");
        letThePageLook();
        assertThat(message()).hasText(DISK_FULL);

        tab("Settings").click(); // which has nothing to do with it
        assertThat(message()).isHidden();
        expectFailedRequests();
    }

    @Test
    void settingsThatCannotBeSavedSayWhy() {
        open("Settings");
        letThePageLook();
        breakRequests("settings");

        button("Save settings").click();

        assertThat(page.locator("#settings-result")).hasText("Not saved.");
        assertThat(message()).hasText(DISK_FULL);
        expectFailedRequests();
    }

    @Test
    void anExportThatFailsSaysWhy() throws Exception {
        collect();
        open("Data");
        assertThat(total()).containsText("2,172"); // until then, there is nothing to download
        breakRequests("dataset/export");

        button("Download CSV").click();

        assertThat(page.locator("#export-result")).hasText("IllegalStateException: the disk is full.");
        expectFailedRequests();
    }

    @Test
    void aPageThatCannotStartIsNotJustEmpty() {
        breakRequests("features");
        page.navigate(server.newLink().toString());
        assertThat(message()).hasText(DISK_FULL);
        expectFailedRequests();
    }

    @Test
    void aProblemThatLastsIsReadOutOnce() {
        open("Settings");
        breakRequests("status");
        assertThat(message()).hasText(DISK_FULL);

        // screen readers read an alert again whenever its text is set
        page.evaluate("() => { window.changes = 0; new MutationObserver(list => { window.changes += list.length; })"
            + ".observe(document.getElementById('notice'), {childList: true, characterData: true, subtree: true}); }");
        letThePageLook();
        letThePageLook();

        assertEquals(0, page.evaluate("() => window.changes"));
        expectFailedRequests();
    }

    @Test
    void theMessageStaysInSightAboveTheStrips() throws Exception {
        collect();
        page.setViewportSize(1000, 350); // the strips are higher
        open("Monitors");
        assertThat(page.locator(".more .pen").first()).isVisible();
        breakRequests("strips?*");

        choose("Measurement", "Speed, rpm");
        assertThat(message()).hasText(DISK_FULL);
        page.locator(".more").first().evaluate("strip => strip.scrollIntoView()");

        assertEquals("notice", page.evaluate("() => document.elementFromPoint(500, 10).id"));
        expectFailedRequests();
    }

    private Locator message() {
        return page.getByRole(AriaRole.ALERT);
    }
}
