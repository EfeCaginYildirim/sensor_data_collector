package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import org.junit.jupiter.api.Test;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

class SettingsUiTest extends AbstractUiTest {

    @Test
    void problemsAreNamedLikeTheFieldsOnThePage() {
        open("Settings");
        chooseVendorApi();
        button("Save settings").click();

        assertThat(page.locator("#settings-result")).hasText("Not saved.");
        assertThat(page.locator("#problems li")).hasText(new String[] {"Base URL is required", "Username is required",
            "Password is required", "Plant id is required", "Monitor ids is required", "First day to collect is required"});
        assertThat(field("Base URL")).hasClass("invalid");
        assertEquals("demo", service.settingsForDisplay().get("ui.mode"));
    }

    @Test
    void theVendorsPasswordIsKeptButNeverShown() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            open("Settings");
            fillIn(vendor);
            button("Test connection").click();
            assertThat(page.locator("#settings-result")).hasText("Connected to plant 1 (Demo Plant): 2 of 2 monitors found");

            button("Save settings").click();

            assertThat(page.locator("#settings-result")).hasText("Settings saved.");
            assertThat(field("Password")).hasValue("");
            assertThat(field("Password")).hasAttribute("placeholder", "Saved. Leave empty to keep it");
            button("Test connection").click();
            assertThat(page.locator("#settings-result")).hasText("Connected to plant 1 (Demo Plant): 2 of 2 monitors found");
        }
    }

    private void fillIn(FakeMonitoringServer vendor) {
        chooseVendorApi();
        field("Base URL").fill(vendor.baseUri().toString());
        field("Username").fill("efe");
        field("Password").fill("secret");
        field("Plant id").fill("1");
        field("Monitor ids").fill("11, 12");
        field("First day to collect").fill("2025-05-01");
    }
}
