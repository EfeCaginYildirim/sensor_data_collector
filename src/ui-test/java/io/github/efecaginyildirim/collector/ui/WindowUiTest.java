package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.window.AppWindow;
import io.github.efecaginyildirim.collector.window.FakeWindow;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/** What the page does differently in the app's own window. */
class WindowUiTest extends AbstractUiTest {

    final FakeWindow window = new FakeWindow();

    @Override
    Optional<AppWindow> window() {
        return Optional.of(window);
    }

    @Override
    Optional<UpdateCheck> updates() throws IOException {
        return aNewVersion();
    }

    @Test
    void theBrowserShowsWhatIsNewAndNotTheWindow() {
        open("Settings");
        page.evaluate("() => document.addEventListener('click', event => { window.followed = !event.defaultPrevented; })");
        Locator links = page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("See what's new"));
        assertThat(links).hasCount(2); // below the tabs and in the settings

        for (Locator link : links.all()) {
            window.openedInBrowser.clear();
            link.click();
            assertEquals(false, page.evaluate("followed"));
            page.waitForCondition(() -> !window.openedInBrowser.isEmpty());
            assertEquals(List.of(URI.create("https://github.com/EfeCaginYildirim/sensor_data_collector/releases/tag/v2.4.0")),
                window.openedInBrowser);
        }
    }

    @Test
    void theSystemsDialogDecidesWhereAFileIsSaved() throws Exception {
        collect();
        open("Data");
        assertThat(total()).containsText("2,172");
        Path file = dir.resolve("pump.csv");
        window.saveAs = Optional.of(file);
        button("Save as CSV…").click();
        assertThat(page.locator("#export-result")).hasText(Pattern.compile("Saved pump\\.csv \\(\\d+ KB\\)\\."));
        assertEquals(1 + 2172, Files.readAllLines(file).size());

        window.saveAs = Optional.empty(); // the user cancels
        button("Save as CSV…").click();
        assertThat(page.locator("#export-result")).hasText("");
        assertThat(button("Save as CSV…")).isEnabled();
    }

    @Test
    void quittingLeavesThePageAsItIsBecauseTheWindowMayAskFirst() throws Exception {
        open("Settings");
        button("Quit app").click();
        assertTrue(quit.await(5, TimeUnit.SECONDS));
        assertThat(button("Quit app")).isVisible();
    }

    @Test
    void theDailyCollectionCanGoOnAfterTheWindowIsClosed() {
        open("Settings");
        Locator daily = field("Collect every day while the app is open");
        Locator afterwards = field("Also after the window is closed");
        assertThat(afterwards).isDisabled(); // there is nothing that could go on
        assertThat(afterwards).not().isChecked();
        assertThat(afterwards).hasAccessibleDescription(Pattern.compile("Closing the window then leaves an icon .* On Linux, .*"));

        daily.focus();
        page.keyboard().press("Space");
        assertThat(afterwards).isEnabled();
        afterwards.focus();
        page.keyboard().press("Space");
        button("Save settings").click();
        assertThat(page.locator("#settings-result")).hasText("Settings saved.");
        assertTrue(service.background().isPresent());

        page.reload();
        assertThat(afterwards).isChecked();
        daily.uncheck();
        assertThat(afterwards).isDisabled();
        button("Save settings").click();
        assertThat(page.locator("#settings-result")).hasText("Settings saved.");
        assertTrue(service.background().isEmpty());
    }

    @Test
    void theContextMenuOnlyOpensWhereSomethingCanBeCopiedOrPasted() {
        open("Settings");
        String opens = "e => e.dispatchEvent(new MouseEvent('contextmenu', {bubbles: true, cancelable: true}))";
        assertEquals(false, page.locator("h2 >> visible=true").evaluate(opens));
        assertEquals(true, field("Days of history").evaluate(opens));
    }
}
