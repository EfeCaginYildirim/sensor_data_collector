package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

class MonitorsUiTest extends AbstractUiTest {

    @Test
    void theFirstStartLeadsToACollection() {
        open("Monitors");
        assertThat(page.getByText("No data yet. Collect once to fetch the history")).isVisible();
        assertThat(page.locator("#detail")).isHidden();

        button("Collect now").click();

        assertThat(tab("Collect")).hasAttribute("aria-selected", "true");
        assertThat(page.locator("#run-headline")).hasText("Last run: Success");
        assertThat(page.locator("#runs tbody td")).hasText(new Pattern[] {Pattern.compile("Jun 1, 2025.+7:00.PM"),
            Pattern.compile("Success"), Pattern.compile("\\d+\\.\\d s"), Pattern.compile("2,718"), Pattern.compile("none")});
        tab("Monitors").click();
        assertThat(page.locator(".monitor")).hasCount(6);
    }

    @Test
    void theMonitorInTheWorstHealthIsShownFirst() throws Exception {
        collect();
        open("Monitors");

        assertThat(page.locator(".monitor[aria-pressed=true]")).containsText("Monitor 1001");
        assertThat(page.locator("#detail-title")).hasText(name(1001));
        assertThat(page.locator("#chart-note")).hasText("362 samples.");
        assertThat(page.locator("#chart .u-label")).hasText(new String[] {"Time", "Kurtosis X", "BPFO amplitude (outer race)"});
    }

    @Test
    void theChartFollowsTheChosenMonitorAndMeasurements() throws Exception {
        collect();
        open("Monitors");

        monitor(1004).click();
        choose("Left axis", "Speed (rpm)");
        choose("Right axis", "None");

        assertThat(page.locator("#detail-title")).hasText(name(1004));
        assertThat(page.locator("#chart .u-label")).hasText(new String[] {"Time", "Speed (rpm)"});
    }

    private Locator monitor(int id) {
        return page.locator(".monitor[data-monitor-id='" + id + "']");
    }

    private String name(int id) {
        return service.monitors().stream().filter(m -> m.monitorId() == id).map(m -> m.machineName() + " " + m.monitorName()).findFirst().orElseThrow();
    }
}
