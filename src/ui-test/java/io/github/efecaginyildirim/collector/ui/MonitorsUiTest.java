package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MonitorsUiTest extends AbstractUiTest {

    @Test
    void theFirstStartLeadsToACollection() {
        open("Monitors");
        assertThat(page.getByText("Collect once to fetch the history")).isVisible();
        assertThat(page.locator("#monitors-sheet")).isHidden();

        button("Collect now").click();

        assertThat(tab("Collect")).hasAttribute("aria-selected", "true");
        assertThat(page.locator("#collect-title")).hasText(Pattern.compile("Collected until Jun.1,.2025.+7:00.PM"));
        assertThat(page.locator("#runs tbody td")).hasText(new Pattern[] {Pattern.compile("Jun.1,.2025.+7:00.PM"),
            Pattern.compile("Success"), Pattern.compile("\\d+\\.\\d s"), Pattern.compile("2,718"), Pattern.compile("none")});
        tab("Monitors").click();
        assertThat(monitors()).hasCount(6);
    }

    @Test
    void monitorsThatNeedAttentionComeFirst() throws Exception {
        collect();
        open("Monitors");

        assertThat(page.locator("#monitors-title")).hasText("2 of 6 monitors need attention");
        assertThat(page.locator("#monitors-meta")).hasText(Pattern.compile("Data until .+7:00.PM\\. Daily collection is off\\."));
        assertThat(monitors()).containsText(new String[] {"Bearing DE", "Bearing NDE", "Bearing NDE", "Bearing DE", "Bearing DE", "Bearing NDE"});
        assertThat(page.locator(".state")).hasText(new String[] {"Caution", "Caution", "Normal", "Normal", "Normal", "Normal"});
        assertThat(page.locator(".alert")).hasCount(2);
    }

    @Test
    void theOpenMonitorTellsEverythingAboutItself() throws Exception {
        collect();
        open("Monitors");

        assertThat(monitor("Motor M-01 Bearing DE")).hasAttribute("aria-expanded", "true");
        assertThat(open()).containsText("Monitor 1001");
        assertThat(open().locator(".limit")).hasText(new String[] {"Warning 7.1", "Caution 4.5", "Elevated 2.8"});
        assertThat(open().locator(".severity")).isVisible();
        assertThat(open().locator(".facts .detail")).hasText(new Pattern[] {Pattern.compile("Health \\d+ of 100, 1.alarm"),
            Pattern.compile("Temperature: \\d\\d\\.\\d"), Pattern.compile("362 samples"), Pattern.compile("Data until .+7:00.PM\\.")});
        assertThat(page.locator(".more .num")).hasText(new Pattern[] {Pattern.compile("\\d\\.\\d\\d"), Pattern.compile("0\\.\\d{3}")});
    }

    @Test
    void aMonitorOpensAndClosesWithAClick() throws Exception {
        collect();
        open("Monitors");

        monitor("Motor M-03 Bearing DE").click();
        assertThat(open()).containsText("Monitor 1005");
        assertThat(page.locator(".more")).hasCount(2);

        monitor("Motor M-03 Bearing DE").click();
        assertThat(open()).hasCount(0);
        assertThat(page.locator(".more")).hasCount(0);

        collect(); // new data is no reason to open one again
        assertThat(page.locator("#monitors-title")).hasText("2 of 6 monitors need attention");
        letThePageLook();
        assertThat(open()).hasCount(0);
    }

    @Test
    void theStripsFollowTheChosenMeasurements() throws Exception {
        collect();
        open("Monitors");
        assertThat(page.locator("#monitors-sheet .dates .scale")).hasText("0 to 8");

        choose("Measurement", "Temperature");
        assertThat(page.locator("#monitors-sheet .dates .scale")).hasText("0 to 100");
        assertThat(open().locator(".limit")).hasText(new String[] {"Warning 80", "Caution 70", "Elevated 60"});
        assertThat(open().locator(".about")).containsText("RMS velocity X: 5.05"); // the reason for "Caution"

        choose("Measurement", "Speed, rpm");
        assertThat(open().locator(".limit")).hasCount(0);
        assertThat(open().locator(".severity")).isHidden();

        page.getByRole(AriaRole.COMBOBOX, new Page.GetByRoleOptions().setName("Further measurement")).last().selectOption("VRMSY");
        assertThat(page.locator(".more").last()).containsText("RMS velocity Y, mm/s0 to 8");
        assertThat(page.locator(".more").last().locator(".num")).hasText(Pattern.compile("\\d\\.\\d\\d"));
    }

    @Test
    void theStripsBelongToTheMonitorClickedLast() throws Exception {
        collect();
        open("Monitors");
        Locator kurtosis = page.locator(".more .num").first();
        assertThat(kurtosis).not().hasText("–");
        List<Route> held = new ArrayList<>();
        page.route("**/api/strips?*monitors=1002", held::add);

        monitor("Motor M-01 Bearing NDE").click();
        page.waitForCondition(() -> held.size() >= 2);
        monitor("Motor M-02 Bearing DE").click();
        assertThat(kurtosis).not().hasText("–");
        String of1003 = kurtosis.textContent();

        answerLate(held.get(0));

        assertEquals(of1003, kurtosis.textContent());
    }

    @Test
    void aMonitorCanBeClosedBeforeItsStripsHaveArrived() throws Exception {
        collect();
        open("Monitors");
        assertThat(page.locator(".more .pen").first()).isVisible();
        List<Route> held = new ArrayList<>();
        page.route("**/api/strips?*monitors=1002", held::add);

        monitor("Motor M-01 Bearing NDE").click();
        page.waitForCondition(() -> held.size() >= 2);
        monitor("Motor M-01 Bearing NDE").click();
        answerLate(held.get(0));

        assertThat(page.locator(".more")).hasCount(0);
    }

    @Test
    void theTimeRangeCanBeShorterOrLonger() throws Exception {
        assertEquals(List.of(), service.updateSettings(Map.of("demo.history-days", "400")));
        collect();
        open("Monitors");
        time().focus();
        page.keyboard().press("Home"); // which stays where the time range starts
        assertThat(page.locator("#monitors-sheet .when")).hasText(Pattern.compile("Mar.3,.2025.+"));

        field("30 days").check();
        time().focus();
        page.keyboard().press("Home");
        assertThat(page.locator("#monitors-sheet .when")).hasText(Pattern.compile("May.2,.2025.+"));

        field("All").check();
        assertThat(open().locator(".facts")).containsText("1,602 samples, averaged here");
        time().focus();
        page.keyboard().press("Home");
        assertThat(page.locator("#monitors-sheet .when")).hasText(Pattern.compile("Apr.2\\d,.2024.+"));
    }

    @Test
    void thePointerLooksBackInTime() throws Exception {
        collect();
        open("Monitors");
        Locator now = open().locator(".num");
        assertThat(now).isVisible();
        BoundingBox track = open().locator(".track").boundingBox();

        page.mouse().move(track.x + 1, track.y + 50);
        assertThat(page.locator("#monitors-sheet .when")).hasText(Pattern.compile("Mar.3,.2025.+PM"));
        assertThat(now).isHidden();
        assertThat(open().locator(".then")).hasText(Pattern.compile("1\\.\\d\\d")); // it was fine then
        assertThat(page.locator(".more .then").first()).hasText(Pattern.compile("\\d\\.\\d\\d"));

        page.mouse().move(track.x - 50, track.y + 50); // over the name
        assertThat(page.locator("#monitors-sheet .when")).isHidden();
        assertThat(now).isVisible();
    }

    @Test
    void theKeyboardLooksBackInTimeToo() throws Exception {
        collect();
        open("Monitors");
        assertThat(time()).hasAttribute("aria-valuetext", Pattern.compile("Jun.1,.2025.+PM\\. Motor M-01 Bearing DE, RMS velocity X: 5\\.05"));

        time().focus();
        page.keyboard().press("Home");
        assertThat(time()).hasAttribute("aria-valuetext", Pattern.compile("Mar.3,.2025.+PM\\. Motor M-01 Bearing DE, RMS velocity X: 1\\.\\d\\d"));
        page.keyboard().press("ArrowRight");
        assertThat(time()).hasAttribute("aria-valuetext", Pattern.compile("Mar.4,.2025.+AM\\. .+"));

        page.keyboard().press("Escape");
        assertThat(page.locator("#monitors-sheet .when")).isHidden();
        assertThat(open().locator(".num")).isVisible();
    }

    @Test
    void aMonitorWithoutAnyDataSaysSo() {
        page.route("**/api/monitors", route -> route.fulfill(new Route.FulfillOptions()
            .setBody("[{\"monitorId\": 7, \"basicSamples\": 0, \"computedSamples\": 0}]")));
        page.route("**/api/strips?*", route -> route.fulfill(new Route.FulfillOptions()
            .setBody("[{\"monitorId\": 7, \"times\": [], \"values\": [], \"sourceRows\": 0}]")));
        open("Monitors");

        assertThat(page.locator("#monitors-title")).hasText("No monitor needs attention");
        assertThat(page.locator("#monitors-meta")).hasText("Not collected yet. Daily collection is off.");
        assertThat(open()).containsText("Monitor 7");
        assertThat(open().locator(".num")).hasText("–");
        assertThat(open().locator(".state")).hasText("No reading");
        assertThat(open().locator(".pen")).isHidden();
    }

    /** The names of the monitors, from top to bottom. */
    private Locator monitors() {
        return page.locator("#monitors-sheet button.name");
    }

    private Locator monitor(String name) {
        return page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name));
    }

    /** The strip of the open monitor. */
    private Locator open() {
        return page.locator("#monitors-sheet .strip.open");
    }

    private Locator time() {
        return page.getByRole(AriaRole.SLIDER, new Page.GetByRoleOptions().setName("Look back in time"));
    }
}
