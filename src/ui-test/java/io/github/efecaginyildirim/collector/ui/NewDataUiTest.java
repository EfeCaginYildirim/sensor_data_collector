package io.github.efecaginyildirim.collector.ui;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Data tab stays open while collections come and go, which may take less time than the page's next look. */
class NewDataUiTest extends AbstractUiTest {

    @Test
    void theDataTabShowsWhatACollectionBroughtWithoutBeingOpenedAgain() throws Exception {
        open("Data");
        assertThat(page.locator("#data-empty")).isVisible();

        collect();
        assertThat(page.locator("#funnel")).containsText("2,172");

        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));
        collect();
        assertThat(page.locator("#funnel")).containsText("2,896"); // every monitor was chosen, so the new ones are, too
    }

    @Test
    void aNewMonitorDoesNotChangeWhatWasChosen() throws Exception {
        collect();
        open("Data");
        field("Motor M-01 Bearing DE (1001)").uncheck();
        assertThat(page.locator("#funnel")).containsText("1,810");

        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));
        collect();

        assertThat(page.locator("#filter-monitors input")).hasCount(8);
        assertThat(page.locator("#filter-monitors input:checked")).hasCount(5);
        assertThat(page.locator("#funnel")).containsText("1,810");
    }

    @Test
    void theChosenSelectionStaysChosen() throws Exception {
        collect();
        open("Data");
        for (String name : List.of("A", "B")) {
            field("Save current as").fill(name);
            button("Save").click();
            assertThat(page.locator("#preset-select")).hasValue(name);
        }

        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));
        collect();

        assertThat(page.locator("#filter-monitors input")).hasCount(8);
        assertThat(page.locator("#preset-select")).hasValue("B"); // what "Delete" would delete
    }
}
