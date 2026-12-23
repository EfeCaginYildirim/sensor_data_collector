package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CollectUiTest extends AbstractUiTest {

    @Test
    void aRunShowsOnThePaperHowFarEachMonitorIs() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject(r -> r.monitorId().orElse(0) == 12, FakeMonitoringServer.Fault.delay(Duration.ofSeconds(60)), -1);
            useVendor(vendor);
            open("Collect");
            assertThat(title()).hasText("Nothing collected yet");
            assertThat(page.locator("#collect-sheet")).isHidden();

            button("Collect now").click();

            assertThat(button("Collecting…")).isDisabled();
            assertThat(title()).hasText("Collecting, 2 of 4 time ranges fetched");
            assertThat(page.locator("#collect-meta")).hasText(Pattern.compile("This run fetches everything since May.1,.2025\\."));
            assertThat(page.locator("#meter")).hasAttribute("aria-valuenow", "50");
            assertThat(monitors()).hasCount(2);
            assertThat(monitors().first()).containsText("Collected");
            assertThat(monitors().first().locator(".line")).hasAttribute("d", Pattern.compile("M.+"));
            assertThat(monitors().first().locator(".box")).hasCount(0);
            assertThat(monitors().last()).containsText("Fetching0 of 2 time ranges");
            assertThat(monitors().last().locator(".box.fetching")).hasCount(1); // both ranges are next to each other
            assertThat(monitors().last().locator(".note")).hasText(Pattern.compile("Fetching May.1,.2025 to Jun.1,.2025"));
        }
    }

    @Test
    void aRunThatMissedAMonitorSaysWhichOneAndWhy() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject(r -> r.monitorId().orElse(0) == 12, FakeMonitoringServer.Fault.status(500), -1);
            useVendor(vendor);
            open("Collect");

            button("Collect now").click();

            assertThat(title()).hasText("Partly collected");
            assertThat(page.locator("#collect-meta")).hasText("Monitors with missing data: 1 of 2. The next run fetches what is missing. Daily collection is off.");
            assertThat(monitors().last()).containsText("Monitor 12");
            assertThat(monitors().last().locator(".about")).hasText("Failed");
            assertThat(monitors().last().locator(".note")).hasText("Not collected");
            assertThat(monitors().last().locator(".trouble")).containsText("HTTP 500");
            assertThat(monitors().first().locator(".trouble")).isHidden();
            assertThat(page.locator("#runs tbody tr")).containsText("1 of 2");

            stop(); // the next start of the app still knows it
            start();
            open("Collect");
            assertThat(title()).hasText("Partly collected");
            assertThat(monitors()).containsText(new String[] {"Collected"});
        }
    }

    @Test
    void whatStoppedTheWholeRunIsSaidOnce() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject("/plants/1", FakeMonitoringServer.Fault.status(403), -1);
            useVendor(vendor);
            open("Collect");

            button("Collect now").click();

            assertThat(title()).hasText("The last collection failed");
            assertThat(page.locator("#collect-meta")).containsText("Fetching plant 1 failed: ");
            assertThat(monitors().locator(".about")).hasText(new String[] {"Failed", "Failed"});
            assertThat(monitors().locator(".trouble").first()).isHidden();
            assertThat(page.locator("#runs tbody td").nth(1)).containsText("HTTP 403");
        }
    }

    @Test
    void whyAMonitorFailedIsSaidAtOnceEvenIfTheRunBeforeFailedAsAWhole() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject("/plants/1", FakeMonitoringServer.Fault.status(403), 1);
            vendor.inject(r -> r.monitorId().orElse(0) == 11, FakeMonitoringServer.Fault.status(404), -1);
            vendor.inject(r -> r.monitorId().orElse(0) == 12, FakeMonitoringServer.Fault.delay(Duration.ofSeconds(60)), -1);
            useVendor(vendor);
            open("Collect");
            button("Collect now").click();
            assertThat(title()).hasText("The last collection failed");

            button("Collect now").click();

            assertThat(monitors().last()).containsText("Fetching");
            assertThat(monitors().first().locator(".trouble")).containsText("HTTP 404");
        }
    }

    @Test
    void theLastRunIsOneOfTheChosenDataSource() throws Exception {
        collect(); // the demo
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject("/plants/1", FakeMonitoringServer.Fault.status(403), -1);
            useVendor(vendor);
            open("Collect");
            assertThat(title()).hasText("Nothing collected yet");
            assertThat(page.locator("#report")).isHidden();
            button("Collect now").click();
            assertThat(title()).hasText("The last collection failed");

            assertEquals(List.of(), service.updateSettings(Map.of("ui.mode", "demo")));
            open("Collect");

            assertThat(title()).hasText(Pattern.compile("Collected until Jun.1,.2025.+"));
            assertThat(page.locator("#report pre")).containsText("SUCCESS");
        }
    }

    @Test
    void theStripsBelongToTheDataSourceThatIsChosenDuringARun() throws Exception {
        collect(); // the demo
        SyntheticFleet others = SyntheticFleet.create(1, List.of(1001, 1002), SyntheticFleet.Options.defaults(7, CollectorServiceTest.NOW));
        try (FakeMonitoringServer vendor = FakeMonitoringServer.start(others, CollectorServiceTest.CLOCK, "efe", "secret")) {
            vendor.inject(r -> r.monitorId().orElse(0) == 1002, FakeMonitoringServer.Fault.delay(Duration.ofSeconds(4)), 1);
            useVendor(vendor);
            open("Collect");
            button("Collect now").click();
            Locator line = monitors().first().locator(".line");
            assertThat(line).hasAttribute("d", Pattern.compile("M.+"));

            assertEquals(List.of(), service.updateSettings(Map.of("ui.mode", "demo")));
            assertThat(monitors()).hasCount(6); // the run has ended

            String shown = line.getAttribute("d");
            tab("Settings").click();
            tab("Collect").click();
            assertThat(monitors()).hasCount(6);
            letThePageLook();
            assertEquals(line.getAttribute("d"), shown);
        }
    }

    @Test
    void aRunWithoutItsSettingsSaysWhereToCompleteThem() throws Exception {
        Files.writeString(Files.createDirectories(dir.resolve("app")).resolve("settings.properties"), "ui.mode=api\n");
        open("Collect");

        button("Collect now").click();

        assertThat(title()).hasText("The last collection could not start");
        assertThat(page.locator("#collect-meta")).hasText("Some settings were incomplete. Complete them in the Settings tab, then collect again.");
        page.getByText("Report of the last run").click();
        assertThat(page.locator("#report pre")).containsText("api.base-url is required");
        errors.removeIf(error -> error.contains("status of 422"));
    }

    @Test
    void aRunThatStartsByItselfAppearsToo() throws Exception {
        open("Collect");
        assertThat(title()).hasText("Nothing collected yet");

        collect();

        assertThat(title()).hasText(Pattern.compile("Collected until Jun.1,.2025.+7:00.PM"));
        assertThat(monitors()).containsText(new String[] {"Motor M-01Bearing DE", "Motor M-01Bearing NDE", "Motor M-02Bearing DE",
            "Motor M-02Bearing NDE", "Motor M-03Bearing DE", "Motor M-03Bearing NDE"});
        assertThat(monitors().first().locator(".about")).hasText("Collected453 new rows");
        assertThat(page.locator("#runs tbody tr")).hasCount(1);
    }

    private Locator title() {
        return page.locator("#collect-title");
    }

    private Locator monitors() {
        return page.locator("#collect-sheet .strip");
    }
}
