package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ColorScheme;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

class SettingsUiTest extends AbstractUiTest {

    static final String LIGHT = "rgb(252, 253, 251)";
    static final String DARK = "rgb(19, 26, 22)";

    @ParameterizedTest(name = "problemsAreNamedLikeTheFieldsOnThePage, {0}")
    @CsvSource({"Save settings, Not saved.", "Test connection, ''"})
    void problemsAreNamedLikeTheFieldsOnThePage(String button, String result) {
        open("Settings");
        chooseVendorApi();
        field("Monitor ids").fill("11, x");
        button(button).click();

        assertThat(page.locator("#problems li")).hasText(new String[] {"“Base URL” is required", "“Username” is required",
            "“Password” is required", "“Plant id” is required", "“Monitor ids” is invalid: not positive integers: [x]",
            "“First day to collect” is required"});
        assertThat(page.locator("#problems")).isInViewport();
        assertThat(page.locator("#settings-result")).hasText(result);
        assertThat(field("Base URL")).hasAttribute("aria-invalid", "true");
        assertThat(field("Parallel requests")).hasAttribute("aria-invalid", "false");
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

    @Test
    void aDifferentServerNeedsThePasswordAgain() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12); FakeMonitoringServer other = vendor(11, 12)) {
            useVendor(vendor);
            open("Settings");
            assertThat(field("Base URL")).hasValue(vendor.baseUri().toString());
            field("Base URL").fill(other.baseUri().toString());

            for (String button : List.of("Test connection", "Save settings")) {
                button(button).click();
                assertThat(page.locator("#problems li")).hasText("“Password” must be entered again, because the base URL has changed");
            }
            assertThat(field("Password")).hasAttribute("aria-invalid", "true");
            assertEquals(List.of(), other.requests());

            field("Password").fill("secret");
            button("Test connection").click();
            assertThat(page.locator("#settings-result")).hasText("Connected to plant 1 (Demo Plant): 2 of 2 monitors found");
        }
    }

    @Test
    void nothingOfTheDemoIsLeftAfterSwitchingToTheVendor() throws Exception {
        collect();
        open("Monitors");
        assertThat(page.locator(".strip")).hasCount(6 + 2);
        tab("Data").click();
        assertThat(page.locator("#filter-monitors label")).hasCount(6);
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            tab("Settings").click();
            fillIn(vendor);
            button("Save settings").click();
            assertThat(page.locator("#settings-result")).hasText("Settings saved.");

            tab("Monitors").click();
            assertThat(page.getByText("Collect once to fetch the history")).isVisible();
            assertThat(page.locator("#monitors-sheet")).isHidden();

            button("Collect now").click();
            assertThat(page.locator("#collect-title")).containsText("Collected until ");
            tab("Data").click();
            Locator monitors = page.locator("#filter-monitors label");
            assertThat(monitors).hasCount(2);
            assertThat(monitors.first()).containsText("(11)");
            assertThat(page.locator("#filter-monitors input:checked")).hasCount(2);
        }
    }

    @Test
    void theColoursAreThoseOfTheSystemUntilTheUserChooses() {
        open("Settings");
        assertPaperIs(LIGHT);
        theSystemTurns(ColorScheme.DARK);
        assertPaperIs(DARK);

        chooseColours("Light");
        assertPaperIs(LIGHT);

        theSystemTurns(ColorScheme.LIGHT);
        chooseColours("Dark");
        assertPaperIs(DARK);
        page.reload();
        assertPaperIs(DARK);
        assertThat(field("Dark")).isChecked();

        chooseColours("Like the system");
        assertPaperIs(LIGHT);
    }

    private void theSystemTurns(ColorScheme colours) {
        page.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(colours));
    }

    private void chooseColours(String name) {
        field(name).check();
        button("Save settings").click();
        assertThat(page.locator("#settings-result")).hasText("Settings saved.");
    }

    private void assertPaperIs(String colour) {
        assertThat(page.locator("html")).hasCSS("background-color", colour);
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
