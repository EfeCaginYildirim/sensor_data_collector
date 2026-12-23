package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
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
        assertThat(total()).containsText("2,172");

        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));
        collect();
        assertThat(total()).containsText("2,896"); // every monitor was chosen, so the new ones are, too
    }

    @Test
    void aNewMonitorDoesNotChangeWhatWasChosen() throws Exception {
        collect();
        open("Data");
        openMenu("Monitors");
        field("Motor M-01 Bearing DE (1001)").uncheck();
        assertThat(total()).containsText("1,810");

        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));
        collect();

        assertThat(page.locator("#filter-monitors input")).hasCount(8);
        assertThat(page.locator("#filter-monitors input:checked")).hasCount(5);
        assertThat(total()).containsText("1,810");
    }

    @Test
    void aRangeThatIsBeingMarkedComesFirst() throws Exception {
        collect();
        open("Data");
        assertThat(total()).containsText("2,172");
        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));

        dragAcrossTheFirstStrip();
        collectAndLetThePageLook();
        assertThat(total()).containsText("2,172");
        page.mouse().up();
        field("Reason").fill("Sensor remounted");

        assertThat(total()).containsText("2,896");
        assertThat(field("Reason")).hasValue("Sensor remounted");
        assertThat(page.locator("#data-sheet .selection >> visible=true")).hasCount(1);
    }

    @Test
    void newDataThatArrivesWhileARangeIsBeingMarkedWaits() throws Exception {
        collect();
        open("Data");
        assertThat(total()).containsText("2,172");
        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));
        List<Route> held = new ArrayList<>();
        page.route("**/api/dataset/preview", route -> {
            if (held.isEmpty()) {
                held.add(route);
            } else {
                route.resume();
            }
        });
        collect();
        page.waitForCondition(() -> !held.isEmpty());
        dragAcrossTheFirstStrip();

        answerLate(held.get(0));
        assertThat(total()).containsText("2,172");
        page.mouse().up();

        assertThat(field("Reason")).isFocused();
        assertThat(total()).containsText("2,896");
        assertThat(page.locator("#data-sheet .selection >> visible=true")).hasCount(1);
    }

    @Test
    void aDateThatIsBeingTypedIsNoMistakeYet() throws Exception {
        collect();
        open("Data");
        assertThat(total()).containsText("2,172");
        // as in a web view without a date picker
        field("From").evaluate("from => Object.defineProperty(from, 'value', { value: '2025-0' })");

        collectAndLetThePageLook();

        assertThat(page.getByRole(AriaRole.ALERT)).isHidden();
    }

    @Test
    void oldNumbersDoNotPassForNewOnesAfterAnError() throws Exception {
        collect();
        open("Data");
        assertThat(total()).containsText("2,172");
        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));

        breakRequests("dataset/preview");
        collect();
        assertThat(page.getByRole(AriaRole.ALERT)).hasText(DISK_FULL);
        assertThat(total()).containsText("2,172");
        assertThat(button("Download CSV")).isDisabled(); // it would save something else than the tab shows

        page.unrouteAll();
        openMenu("Time range");
        field("From").fill("2025-03-01"); // before the first sample
        assertThat(total()).containsText("2,896");
        assertThat(page.getByRole(AriaRole.ALERT)).isHidden();
        assertThat(button("Download CSV")).isEnabled();
        expectFailedRequests();
    }

    private void collectAndLetThePageLook() throws InterruptedException {
        collect();
        String run = service.status().runId().orElseThrow();
        page.waitForResponse(answer -> answer.url().endsWith("/api/status") && answer.text().contains(run), () -> { });
        letThePageLook();
    }
}
