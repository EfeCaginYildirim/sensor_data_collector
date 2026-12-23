package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Download;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.SelectOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

class DataUiTest extends AbstractUiTest {

    @BeforeEach
    void openWithData() throws Exception {
        collect();
        open("Data");
        assertThat(rows()).hasText("2,172");
    }

    @Test
    void theFileHasTheRowsThatThePageAnnounced() throws Exception {
        choose("Sampling", "Daily means");
        button("Add an exclusion rule").click();
        Locator rule = page.locator(".rule");
        rule.getByLabel("Column").selectOption(new SelectOption().setLabel("Kurtosis X"));
        rule.getByLabel("Value").fill("8");
        assertThat(step("Matching the rule")).hasText("− 180");
        choose("Format", "Semicolon separated, decimal comma (Excel in Turkish, French, German)");

        Download download = page.waitForDownload(() -> button("Download CSV").click());

        List<String> lines = Files.readAllLines(download.path());
        assertEquals("time_utc;monitor_id;KURTACCLX;RPM;BPFO;LOAD;VRMSX;VRMSY;VRMSZ", lines.get(0));
        assertEquals(number(rows()), lines.size() - 1);
        assertThat(page.locator("#export-result")).hasText(Pattern.compile("Downloaded dataset-\\d{8}-\\d{4}\\.csv \\(\\d+ KB\\)\\."));
    }

    @Test
    void aMistakeIsExplainedAndNothingCanBeExportedUntilItIsFixed() {
        field("From").fill("2025-05-10");
        field("To").fill("2025-05-01");
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("The first day is after the last day.");
        assertThat(button("Download CSV")).isDisabled();

        field("To").fill("2025-05-10");

        assertThat(rows()).hasText("24"); // four samples of six monitors
        assertThat(page.getByRole(AriaRole.ALERT)).isHidden();
        assertThat(button("Download CSV")).isEnabled();
    }

    @Test
    void aRangeMarkedOnTheChartIsLeftOutUntilItIsIncludedAgain() {
        BoundingBox chart = page.locator("#data-chart .u-over").boundingBox();
        page.mouse().move(chart.x + chart.width / 4, chart.y + chart.height / 2);
        page.mouse().down();
        page.mouse().move(chart.x + chart.width / 2, chart.y + chart.height / 2);
        page.mouse().up();
        assertThat(page.locator("#exclude-range")).containsText("(1001) from ");

        button("Exclude these samples").click();
        assertThat(field("Reason")).hasClass("invalid"); // a reason is needed
        field("Reason").fill("Sensor remounted");
        button("Exclude these samples").click();

        assertThat(page.locator("#exclusions tbody tr")).containsText("Sensor remounted");
        assertThat(rows()).not().hasText("2,172");
        assertEquals("− " + (2172 - number(rows())), step("In manually excluded ranges").innerText());

        button("Include again").click();

        assertThat(rows()).hasText("2,172");
        assertThat(page.locator("#exclusions tbody tr")).containsText("None for the selected monitors.");
    }

    @Test
    void aCollectionThatEndsLeavesARangeThatIsBeingMarked() throws Exception {
        BoundingBox chart = page.locator("#data-chart .u-over").boundingBox();
        page.mouse().move(chart.x + chart.width / 4, chart.y + chart.height / 2);
        page.mouse().down();
        page.mouse().move(chart.x + chart.width / 2, chart.y + chart.height / 2);
        page.mouse().up();
        field("Reason").fill("Sensor remounted");
        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "8")));

        page.waitForResponse("**/api/runs?*", () -> assertDoesNotThrow(this::collect));

        assertThat(field("Reason")).hasValue("Sensor remounted");
        assertThat(rows()).hasText("2,172");
        button("Cancel").click();
        assertThat(rows()).hasText("2,896");
    }

    @Test
    void theChartShowsTheColumnChosenLast() {
        List<Route> held = new ArrayList<>();
        page.route("**/api/dataset/series", route -> {
            if (route.request().postData().contains("\"plot\":[\"RPM\"]")) {
                held.add(route);
            } else {
                route.resume();
            }
        });
        Locator column = page.locator("#chart-feature");
        column.selectOption("RPM");
        page.waitForCondition(() -> !held.isEmpty());
        column.selectOption("LOAD");
        Locator legend = page.locator("#data-chart .u-label").last();
        assertThat(legend).hasText("Load (%)");

        answerLate(held.get(0));

        assertThat(legend).hasText("Load (%)");
    }

    @Test
    void aSavedSelectionBringsBackEveryChoice() {
        field("Motor M-01 Bearing DE (1001)").uncheck();
        field("From").fill("2025-04-01");
        field("To").fill("2025-04-30");
        button("Clear").click();
        field("Speed (rpm)").check();
        button("Add an exclusion rule").click();
        page.locator(".rule").getByLabel("Comparison").selectOption(new SelectOption().setLabel("is at least"));
        page.locator(".rule").getByLabel("Value").fill("0.5");
        choose("Sampling", "Hourly means");
        field("Drop rows with a missing value").check();
        field("Only keep rows that changed").check();
        field("by more than").fill("5");
        choose("Unit", "in absolute value");
        field("Leave out manually excluded ranges").uncheck();
        String chosen = choices();
        field("Save current as").fill("Pump 2 for MATLAB");
        button("Save").click();
        Locator saved = page.locator("#preset-select");
        assertThat(saved).hasValue("Pump 2 for MATLAB");

        page.reload();
        assertThat(rows()).hasText("2,172");
        assertThat(saved).hasValue("Pump 2 for MATLAB");
        assertNotEquals(chosen, choices());
        button("Load").click();

        assertEquals(chosen, choices());
        button("Delete").click();
        assertThat(button("Load")).isDisabled();
    }

    private Locator step(String label) {
        return page.locator(".step", new Page.LocatorOptions().setHasText(label)).locator(".step-value");
    }

    private Locator rows() {
        return step("Rows to export");
    }

    private static int number(Locator shown) {
        return Integer.parseInt(shown.innerText().replace(",", ""));
    }

    private String choices() {
        return (String) page.locator("#filters").evaluate(
            "form => JSON.stringify([...form.elements].map(e => e.type === 'checkbox' ? e.checked : e.value))");
    }
}
