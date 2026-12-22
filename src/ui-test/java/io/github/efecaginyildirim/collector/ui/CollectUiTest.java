package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

class CollectUiTest extends AbstractUiTest {

    @Test
    void aRunShowsHowFarEachMonitorIs() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject(r -> r.monitorId().orElse(0) == 12, FakeMonitoringServer.Fault.delay(Duration.ofSeconds(60)), -1);
            useVendor(vendor);
            open("Collect");
            assertThat(page.locator("#run-headline")).hasText("No run yet in this session");

            button("Collect now").click();

            assertThat(button("Collecting…")).isDisabled();
            Locator monitors = page.locator("#run-monitors tbody tr");
            assertThat(monitors).hasCount(2);
            assertThat(monitors.first()).containsText("Collected");
            assertThat(monitors.last()).containsText("Fetching");
        }
    }

    @Test
    void aRunThatMissedAMonitorSaysWhichOneAndWhy() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            vendor.inject(r -> r.monitorId().orElse(0) == 12, FakeMonitoringServer.Fault.status(500), -1);
            useVendor(vendor);
            open("Collect");

            button("Collect now").click();

            assertThat(page.locator("#run-headline")).hasText("Last run: Partly collected");
            Locator missed = page.locator("#run-monitors tbody tr").last();
            assertThat(missed).containsText("Monitor 12");
            assertThat(missed).containsText("HTTP 500");
            assertThat(page.locator("#runs tbody tr")).containsText("1 of 2");
        }
    }
}
