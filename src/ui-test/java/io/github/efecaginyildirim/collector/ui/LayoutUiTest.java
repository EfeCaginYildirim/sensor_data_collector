package io.github.efecaginyildirim.collector.ui;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LayoutUiTest extends AbstractUiTest {

    @ParameterizedTest
    @ValueSource(strings = {"en", "fr"}) // French texts are longer
    void everyTabFitsIntoTheWidthOfThePage(String language) throws Exception {
        assertEquals(List.of(), service.setLanguage(language));
        collect();
        for (int width : new int[] {1180, 640, 390}) { // the window at first, the smallest it gets, and a phone
            page.setViewportSize(width, 800);
            page.navigate(server.launchUri().toString());
            onEveryTab(tab -> assertEquals(width, page.evaluate("document.documentElement.scrollWidth"), tab + " at " + width));
        }
    }
}
