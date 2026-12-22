package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.window.AppWindow;
import io.github.efecaginyildirim.collector.window.FakeWindow;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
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

    @Test
    void theSystemsDialogDecidesWhereAFileIsSaved() throws Exception {
        collect();
        open("Data");
        assertThat(page.locator("#funnel")).containsText("2,172");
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
    void theContextMenuOnlyOpensWhereSomethingCanBeCopiedOrPasted() {
        open("Settings");
        String opens = "e => e.dispatchEvent(new MouseEvent('contextmenu', {bubbles: true, cancelable: true}))";
        assertEquals(false, page.locator("h2 >> visible=true").evaluate(opens));
        assertEquals(true, field("Days of history").evaluate(opens));
    }
}
