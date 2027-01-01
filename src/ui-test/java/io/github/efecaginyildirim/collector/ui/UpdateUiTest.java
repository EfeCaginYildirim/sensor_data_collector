package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import io.github.efecaginyildirim.collector.update.Edition;
import io.github.efecaginyildirim.collector.update.Releases;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.update.Version;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/** New versions: the question whether to look for them, the line about one, and what the settings say. */
class UpdateUiTest extends AbstractUiTest {

    private static final String RELEASE_PAGE = "https://github.com/EfeCaginYildirim/sensor_data_collector/releases/tag/v2.4.0";
    private static final String LOOK = "Look for a new version once a day";

    private volatile Releases github = () -> new Version(2, 4, 0, true);

    @Override
    Optional<UpdateCheck> updates() {
        return Optional.of(new UpdateCheck(dir.resolve("update.properties"), new Edition(new Version(2, 3, 0, true),
            () -> github.latest()), CollectorServiceTest.CLOCK, service::updatesWanted));
    }

    @Test
    void theAppAsksOnceAndNotBeforeThereIsData() throws Exception {
        open("Monitors");
        letThePageLook();
        assertNothingIsSaid();

        collect();
        assertThat(line()).hasText("Look for a new version once a day? The app would ask GitHub, which sees your IP address.");
        button("No").click();
        assertNothingIsSaid();

        page.reload();
        letThePageLook();
        assertNothingIsSaid();
        tab("Settings").click();
        assertThat(field(LOOK)).not().isChecked();
        assertThat(page.locator("#updates-result")).isEmpty();
    }

    @Test
    void afterAYesEveryTabLeadsToTheReleasePage() throws Exception {
        collect();
        open("Settings");
        button("Yes").click();

        assertThat(line()).hasText("Version 2.4.0 is available.");
        assertThat(field(LOOK)).isChecked();
        page.context().route("https://github.com/**", route -> route.fulfill(new Route.FulfillOptions().setBody("What's new")));
        onEveryTab(tab -> {
            Page opened = page.waitForPopup(() -> link().click());
            assertEquals(RELEASE_PAGE, opened.url());
            assertNull(opened.evaluate("opener"), "it cannot reach back into the app");
            opened.close();
        });
    }

    @Test
    void aHiddenLineIsGoneForGoodButTheSettingsStillTell() throws Exception {
        collect();
        open("Monitors");
        button("Yes").click();
        button("Hide").click();
        assertNothingIsSaid();

        page.reload();
        letThePageLook();
        assertNothingIsSaid();
        tab("Settings").click();
        assertThat(page.locator("#updates-result")).hasText(Pattern.compile("Last look: .*2025.*\\. Version 2\\.4\\.0 is available\\."));
        assertThat(link()).hasAttribute("href", RELEASE_PAGE);
    }

    @Test
    void theSettingsTurnTheLooksOnAndOffAndSayWhatCameOut() {
        github = () -> new Version(2, 3, 0, true);
        open("Settings");
        field(LOOK).check();
        button("Save settings").click();
        assertThat(page.locator("#updates-result")).hasText(Pattern.compile("Last look: .*2025.*\\. This is the newest version\\."));
        assertThat(link()).isHidden();
        assertNothingIsSaid();

        field(LOOK).uncheck();
        button("Save settings").click();
        assertThat(page.locator("#updates-result")).isEmpty();
    }

    @Test
    void onlyTheSettingsMentionAFailure() throws Exception {
        github = () -> {
            throw new IOException("no network");
        };
        collect();
        open("Settings");
        button("Yes").click();

        assertThat(page.locator("#updates-result")).hasText(
            Pattern.compile("Last look: .*2025.*, without a usable answer from GitHub\\. The app tries again a day later\\."));
        assertNothingIsSaid();
        assertThat(page.locator("#notice")).isHidden();
    }

    @Test
    void nothingIsAskedOnceTheAppHasStopped() throws Exception {
        collect();
        open("Settings");
        assertThat(button("Yes")).isVisible();

        button("Quit app").click();

        assertThat(page.locator("#stopped")).isVisible();
        assertThat(button("Yes")).isHidden();
    }

    @Test
    void theKeyboardDoesNotLoseItsPlace() throws Exception {
        collect();
        open("Data");
        button("Yes").focus();
        page.keyboard().press("Enter");
        assertThat(tab("Data")).isFocused();

        button("Hide").focus();
        page.keyboard().press("Space");
        assertThat(tab("Data")).isFocused();
    }

    @Test
    void screenReadersHearTheLineAndWhatTheAnswersBelongTo() throws Exception {
        open("Monitors");
        assertThat(line()).hasRole(AriaRole.STATUS);
        assertThat(line()).isAttached(); // from the beginning, or a new text in it would not be read out
        assertEquals("block", line().evaluate("e => getComputedStyle(e).display"));

        collect();

        assertThat(button("Yes")).hasAccessibleDescription(Pattern.compile("Look for a new version.*"));
        assertThat(button("No")).hasAccessibleDescription(Pattern.compile("Look for a new version.*"));
    }

    @Test
    void anAnswerThatCouldNotBeSavedIsNotForgottenSilently() throws Exception {
        collect();
        open("Monitors");
        breakRequests("updates");

        button("Yes").click();

        assertThat(page.locator("#notice")).hasText(DISK_FULL);
        assertThat(button("Yes")).isVisible();
        expectFailedRequests();
    }

    private Locator line() {
        return page.locator("#news-text");
    }

    private Locator link() {
        return page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("See what's new")).first();
    }

    private void assertNothingIsSaid() {
        assertThat(line()).isEmpty();
        for (String name : List.of("Yes", "No", "Hide")) {
            assertThat(button(name)).isHidden();
        }
        assertEquals(0, ((Number) page.locator("#news").evaluate("e => e.offsetHeight")).intValue(), "it takes no space");
    }
}
