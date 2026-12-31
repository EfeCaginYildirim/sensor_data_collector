package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.update.UpdateCheck;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.options.BoundingBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LayoutUiTest extends AbstractUiTest {

    /** The examples in empty fields that are cut off. Only typed text tells whether it fits. */
    private static final String CUT_OFF = """
        () => {
          document.querySelectorAll("[data-mode]").forEach((group) => { group.hidden = false; }); // demo and vendor API
          return [...document.querySelectorAll("input[placeholder]")].filter((input) => {
            input.value = input.placeholder;
            const cutOff = input.scrollWidth > input.clientWidth;
            input.value = "";
            return cutOff;
          }).map((input) => input.placeholder);
        }""";

    private static final String UPPER_EDGE_IN_SIGHT = """
        (element) => {
          const { left, top } = element.getBoundingClientRect();
          return element.contains(document.elementFromPoint(left + 9, top + 2));
        }""";

    @Override
    Optional<UpdateCheck> updates() throws IOException {
        return aNewVersion(); // which adds a line to every tab
    }

    @ParameterizedTest(name = "everyTabFitsIntoTheWidthOfThePage, {0}")
    @ValueSource(strings = {"en", "fr"}) // French texts are longer
    void everyTabFitsIntoTheWidthOfThePage(String language) throws Exception {
        assertEquals(List.of(), service.setLanguage(language));
        collect();
        for (int width : new int[] {1180, 640, 390}) { // the window at first, the smallest it gets, and a zoomed-in browser
            page.setViewportSize(width, 800);
            page.navigate(server.newLink().toString());
            // wide fonts, so that it does not depend on the system: the first for macOS and Windows, the second for Linux
            page.evaluate("() => document.documentElement.style.setProperty('--font', 'Verdana, \"DejaVu Sans\"')");
            onEveryTab(tab -> {
                assertFits(tab, width);
                if (tab.equals("data")) {
                    for (Locator opener : page.locator("#selection summary, #data-sheet .name").all()) {
                        opener.click();
                        assertFits(opener.innerText(), width);
                        page.keyboard().press("Escape"); // the menu can cover the next one's opener
                    }
                }
            });
        }
    }

    @ParameterizedTest(name = "allColumnsAreInSightInTheSmallestWindow, {0}")
    @ValueSource(strings = {"en", "fr"})
    void allColumnsAreInSightInTheSmallestWindow(String language) throws Exception {
        assertEquals(List.of(), service.setLanguage(language));
        collect();
        page.setViewportSize(640, 452); // without the title bar
        page.navigate(server.newLink().toString());
        page.locator("#tab-data").click();
        assertThat(page.locator("#data-sheet .pen").first()).isVisible();

        page.locator("#selection summary").nth(2).click();

        Locator menu = page.locator(".menu >> visible=true");
        page.waitForCondition(() -> { // the page scrolls a moment later
            BoundingBox box = menu.boundingBox();
            return box.y >= 0 && box.y + box.height <= 452;
        });
    }

    @Test
    void whatTheKeyboardIsOnIsNeverBehindTheRowOfDates() throws Exception {
        collect();
        page.setViewportSize(640, 452);
        for (String tab : List.of("Monitors", "Data")) {
            open(tab);
            Locator names = page.locator("button.name >> visible=true");
            assertThat(names).hasCount(6);
            for (Locator name : names.all().reversed()) { // on the way up, where that row stays at the top
                name.focus();
                page.waitForCondition(() -> (Boolean) name.evaluate(UPPER_EDGE_IN_SIGHT)); // WebKit scrolls a moment later
            }
        }
    }

    @Test
    void theFocusIsMarkedButNotAfterAClick() {
        open("Settings");

        field("Time").focus(); // in WebKit, only a part of it has the focus then
        assertThat(field("Time")).hasCSS("outline-style", "solid");

        Locator daily = field("Collect every day while the app is open");
        daily.click();
        assertThat(daily).hasCSS("outline-style", "none");
    }

    private void assertFits(String what, int width) {
        assertEquals(width, page.evaluate("document.documentElement.scrollWidth"), what + " at " + width);
        assertEquals(List.of(), page.evaluate(CUT_OFF), what + " at " + width);
    }
}
