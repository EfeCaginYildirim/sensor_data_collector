package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ColorScheme;
import io.github.efecaginyildirim.collector.credential.CredentialStore;
import io.github.efecaginyildirim.collector.credential.FakeCredentialStore;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer.Fault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

class SettingsUiTest extends AbstractUiTest {

    static final String LIGHT = "rgb(252, 253, 251)";
    static final String DARK = "rgb(19, 26, 22)";

    final FakeCredentialStore keychain = new FakeCredentialStore();

    @Override
    Optional<CredentialStore> credentials() {
        return Optional.of(keychain);
    }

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
    void aBrowserHasNoWindowThatTheAppCouldGoOnWithout() {
        open("Settings");
        assertThat(field("Collect every day while the app is open")).isVisible();
        assertThat(page.getByText("Also after the window is closed")).isHidden();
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
    void thePageSaysWhereThePasswordIsKept() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            open("Settings");
            fillIn(vendor);
            Locator result = page.locator("#settings-result");
            assertThat(page.locator("#password-place")).hasText("The password is kept in the macOS Keychain.");
            assertThat(field("Password")).hasAccessibleDescription("The password is kept in the macOS Keychain.");

            FakeCredentialStore.Lock lock = keychain.lock();
            button("Save settings").click();
            assertThat(result).hasText("Saving…"); // the system asks the user to unlock the Keychain
            lock.unlock();
            assertThat(result).hasText("Settings saved.");

            keychain.refuse();
            button("Test connection").click();
            assertThat(result).hasText("The password could not be read from the macOS Keychain; try again, or enter it again in the settings.");
            field("Password").fill("secret");
            button("Save settings").click();
            assertThat(result).hasText("Settings saved.");
            assertThat(page.locator("#password-place")).hasText("The password is kept as plain text in the settings file "
                + "as long as the system's password store cannot be used.");
            button("Test connection").click();
            assertThat(result).hasText("Connected to plant 1 (Demo Plant): 2 of 2 monitors found");
        }
    }

    @Test
    void whatThePageSaysAboutThePasswordIsTranslated() throws Exception {
        try (FakeMonitoringServer vendor = vendor(11, 12)) {
            useVendor(vendor);
            assertEquals(List.of(), service.setLanguage("fr"));
            open("Paramètres");
            assertThat(page.locator("#password-place")).hasText("Le mot de passe est conservé dans le trousseau de macOS.");
            Locator result = page.locator("#settings-result");
            field("Mot de passe").fill("wrong");
            button("Tester la connexion").click();
            assertThat(result).hasText("/login: HTTP 401, nom d'utilisateur ou mot de passe refusé (après 1 tentative).");
            vendor.inject("/login", new Fault(308, Map.of("Location", "https://api.example.org/login"), "", Duration.ZERO), 1);
            button("Tester la connexion").click();
            assertThat(result).hasText("/login: HTTP 308, une redirection vers https://api.example.org/login, qui n'est pas suivie ; "
                + "vérifiez l'URL de base (après 1 tentative).");

            keychain.refuse();
            field("Mot de passe").fill("");
            button("Tester la connexion").click();
            String reason = "e mot de passe n'a pas pu être lu dans le trousseau de macOS ; réessayez, ou saisissez-le à nouveau dans les paramètres.";
            assertThat(result).hasText("L" + reason);

            tab("Collecte").click();
            button("Collecter maintenant").click();
            assertThat(page.locator("#collect-meta")).containsText("La récupération du site 1 a échoué : l" + reason);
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
