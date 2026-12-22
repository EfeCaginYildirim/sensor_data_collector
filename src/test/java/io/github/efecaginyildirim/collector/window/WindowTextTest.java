package io.github.efecaginyildirim.collector.window;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WindowTextTest {

    @ParameterizedTest
    @EnumSource
    void everyTextExistsInBothLanguagesWithTheSamePlaceholders(WindowText text) {
        String english = text.in("en", "first", "second");
        String french = text.in("fr", "first", "second");

        assertNotEquals(english, french);
        for (String value : new String[] {"first", "second"}) {
            assertEquals(english.contains(value), french.contains(value), text + ": " + french);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"DOWNLOAD", "QUIT", "CANCEL", "CLOSE"})
    void buttonsAreShortEnoughForWindows(WindowText button) {
        for (String language : List.of("en", "fr")) {
            String label = button.in(language);
            assertTrue(label.length() <= 11, "Windows cuts this off, its message boxes have buttons of one size: " + label);
        }
    }
}
