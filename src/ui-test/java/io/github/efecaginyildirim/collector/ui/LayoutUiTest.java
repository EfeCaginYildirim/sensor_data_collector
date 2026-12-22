package io.github.efecaginyildirim.collector.ui;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LayoutUiTest extends AbstractUiTest {

    @ParameterizedTest(name = "everyTabFitsIntoTheWidthOfThePage, {0}")
    @ValueSource(strings = {"en", "fr"}) // French texts are longer
    void everyTabFitsIntoTheWidthOfThePage(String language) throws Exception {
        assertEquals(List.of(), service.setLanguage(language));
        collect();
        for (int width : new int[] {1180, 640, 390}) { // the window at first, the smallest it gets, and a zoomed-in browser
            page.setViewportSize(width, 800);
            page.navigate(server.launchUri().toString());
            // wide fonts, so that it does not depend on the system: the first for macOS and Windows, the second for Linux
            page.evaluate("() => document.documentElement.style.setProperty('--font', 'Verdana, \"DejaVu Sans\"')");
            onEveryTab(tab -> assertEquals(width, page.evaluate("document.documentElement.scrollWidth"), tab + " at " + width));
        }
    }
}
