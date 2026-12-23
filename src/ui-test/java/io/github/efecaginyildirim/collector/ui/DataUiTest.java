package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Download;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.SelectOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

class DataUiTest extends AbstractUiTest {

    @BeforeEach
    void openWithData() throws Exception {
        collect();
        open("Data");
        assertThat(total()).hasText("2,172 rows, 9 columns");
    }

    @Test
    void theFileHasTheRowsThatThePageAnnounced() throws Exception {
        openMenu("Rows");
        choose("Sampling", "Daily means");
        button("Add a rule").click();
        Locator rule = page.locator(".rule");
        rule.getByLabel("Column").selectOption(new SelectOption().setLabel("Kurtosis X"));
        rule.getByLabel("Value").fill("8");
        assertThat(page.locator("#funnel")).hasText(
            Pattern.compile("2,172 samples, minus 180 left out by rules, averaged into \\d+ daily rows\\."));
        assertThat(chosen("rows")).hasText("Daily means, 1 rule");
        button("Done").click();
        choose("Format", "Semicolon separated, decimal comma (Excel in Turkish, French, German)");

        Download download = page.waitForDownload(() -> button("Download CSV").click());

        List<String> lines = Files.readAllLines(download.path());
        assertEquals("time_utc;monitor_id;KURTACCLX;RPM;BPFO;LOAD;VRMSX;VRMSY;VRMSZ", lines.get(0));
        assertEquals(rows(), lines.size() - 1);
        assertThat(page.locator("#export-result")).hasText(Pattern.compile("Downloaded dataset-\\d{8}-\\d{4}\\.csv \\(\\d+ KB\\)\\."));
    }

    @Test
    void aMistakeIsExplainedAndNothingCanBeExportedUntilItIsFixed() {
        Locator problem = page.getByRole(AriaRole.ALERT);
        openMenu("Time range");
        field("From").fill("2025-05-10");
        field("To").fill("2025-05-01");
        assertThat(page.locator(".menu").getByRole(AriaRole.ALERT)).hasText("The first day is after the last day."); // not behind the menu
        assertThat(button("Download CSV")).isDisabled();
        button("Done").click();
        assertThat(problem).isVisible();

        openMenu("Time range");
        field("To").fill("2025-05-10");

        assertThat(total()).hasText("24 rows, 9 columns"); // four samples of six monitors
        assertThat(chosen("range")).hasText(Pattern.compile("May.10,.2025 to May.10,.2025"));
        assertThat(problem).isHidden();
        assertThat(button("Download CSV")).isEnabled();
    }

    @Test
    void aRangeMarkedOnAStripIsLeftOutUntilItIsIncludedAgain() {
        Locator reasons = page.locator("#data-sheet .note");
        dragAcrossTheFirstStrip();
        page.mouse().up();
        assertThat(field("Reason")).isFocused();

        button("Leave out").click();
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("Enter a reason.");
        field("Reason").fill("Sensor remounted");
        button("Leave out").click();

        assertThat(reasons).hasText("Sensor remounted");
        assertThat(field("Reason")).isHidden();
        assertThat(total()).not().hasText("2,172 rows, 9 columns");
        assertThat(page.locator("#funnel")).hasText("2,172 samples, minus " + (2172 - rows()) + " left out by hand.");

        button("Include again").click();

        assertThat(total()).hasText("2,172 rows, 9 columns");
        assertThat(reasons).hasCount(0);
    }

    @Test
    void aRangeCanBeLeftOutWithoutAMouse() {
        Locator name = page.locator("#data-sheet .name").nth(2);
        name.press("Enter");
        assertThat(name).hasAttribute("aria-expanded", "true");
        field("Leave out from (UTC)").fill("2025-05-10 00:00");
        field("Until (UTC)").fill("2025-05-32 00:00");
        field("Reason").fill("Cable replaced");
        field("Reason").press("Enter");
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("Enter both times like 2025-03-03 00:00.");
        assertThat(field("Until (UTC)")).isFocused();
        field("Until (UTC)").fill("2025-05-09 00:00");
        field("Until (UTC)").press("Enter");
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("The range must end after it starts.");

        field("Until (UTC)").fill("2025-05-12 00:00");
        assertThat(page.locator("#data-sheet .strip").nth(2).locator(".selection")).isVisible();
        field("Until (UTC)").press("Enter");

        assertThat(total()).hasText("2,164 rows, 9 columns"); // four samples a day
        assertThat(name).isFocused();
        assertThat(page.locator("#data-sheet .rows").nth(2)).containsText("354 rows");
        name.press("Enter");
        assertThat(page.locator("#ranges")).containsText("Cable replaced");
        field("Reason").press("Escape");
        assertThat(field("Reason")).isHidden();
    }

    @Test
    void theStripsShowTheColumnChosenLast() {
        List<Route> held = new ArrayList<>();
        page.route("**/api/dataset/strips", route -> {
            if (route.request().postData().contains("\"feature\":\"RPM\"")) {
                held.add(route);
            } else {
                route.resume();
            }
        });
        Locator column = page.locator("#data-feature");
        column.selectOption("RPM");
        page.waitForCondition(() -> !held.isEmpty());
        column.selectOption("LOAD");
        Locator axis = page.locator("#data-sheet .axis");
        Pattern load = Pattern.compile(".*Motor M-01 Bearing DE, Load: \\d+\\.\\d");
        assertThat(axis).hasAttribute("aria-valuetext", load);

        answerLate(held.get(0));

        assertThat(axis).hasAttribute("aria-valuetext", load);
    }

    @Test
    void aSavedSelectionBringsBackEveryChoice() {
        openMenu("Monitors");
        field("Motor M-01 Bearing DE (1001)").uncheck();
        openMenu("Time range");
        field("From").fill("2025-04-01");
        field("To").fill("2025-04-30");
        openMenu("Columns");
        button("Clear").click();
        field("Speed, rpm").check();
        openMenu("Rows");
        field("Leave out the time ranges marked by hand").uncheck();
        button("Add a rule").click();
        page.locator(".rule").getByLabel("Comparison").selectOption(new SelectOption().setLabel("is at least"));
        page.locator(".rule").getByLabel("Value").fill("0.5");
        choose("Sampling", "Hourly means");
        field("Drop rows with a missing value").check();
        field("Only keep rows that changed").check();
        field("by more than").fill("5");
        choose("Unit", "in absolute value");
        String chosen = choices();
        openMenu("Saved selections");
        button("Save").click();
        assertThat(page.getByRole(AriaRole.ALERT)).hasText("A preset name needs 1 to 60 printable characters.");
        field("Save current as").fill("Pump 2 for MATLAB");
        button("Save").click();
        assertThat(chosen("preset")).hasText("Pump 2 for MATLAB");

        page.reload();
        assertThat(total()).hasText("2,172 rows, 9 columns");
        assertThat(chosen("preset")).hasText("1 saved");
        assertNotEquals(chosen, choices());
        openMenu("Saved selections");
        button("Load Pump 2 for MATLAB").click();

        assertEquals(chosen, choices());
        assertThat(chosen("preset")).hasText("Pump 2 for MATLAB");
        assertThat(chosen("monitors")).hasText("5 of 6");
        assertThat(chosen("columns")).hasText("1 of 29");
        assertThat(chosen("rows")).hasText("Hourly means, 3 rules");
        openMenu("Saved selections");
        button("Delete Pump 2 for MATLAB").click();
        assertThat(chosen("preset")).hasText("None");
    }

    @Test
    void aMeasurementOrAnAxisIsSelectedAtOnce() {
        openMenu("Columns");
        button("Kurtosis").click(); // X was selected already
        assertThat(chosen("columns")).hasText("9 of 29");
        button("Kurtosis").click();
        assertThat(chosen("columns")).hasText("6 of 29");
        button("Z").click(); // of all seven measurements; that of the velocity was selected already
        assertThat(chosen("columns")).hasText("12 of 29");
        assertThat(total()).hasText("2,172 rows, 14 columns");
    }

    @Test
    void aMenuClosesWhenTheUserGoesOnElsewhere() {
        Locator open = page.locator("#selection details[open]");
        openMenu("Columns");
        button("Clear").click();
        page.keyboard().press("Escape");
        assertThat(open).hasCount(0);
        assertThat(page.locator("#selection summary").nth(2)).isFocused();

        openMenu("Rows");
        openMenu("Saved selections");
        assertThat(open).hasCount(1);
        page.keyboard().press("Shift+Tab"); // to the menu before
        assertThat(open).hasCount(0);

        openMenu("Monitors");
        page.locator("#preview-title").click();
        assertThat(open).hasCount(0);
    }

    private Locator chosen(String name) {
        return page.locator("#chosen-" + name);
    }

    private int rows() {
        return Integer.parseInt(total().innerText().replaceAll(" row.*|,", ""));
    }

    private String choices() {
        return (String) page.locator("#filters").evaluate(
            "form => JSON.stringify([...form.elements].map(e => e.type === 'checkbox' ? e.checked : e.value))");
    }
}
