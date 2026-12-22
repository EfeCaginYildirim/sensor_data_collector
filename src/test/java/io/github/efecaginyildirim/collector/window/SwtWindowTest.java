package io.github.efecaginyildirim.collector.window;

import org.eclipse.swt.graphics.Rectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** The window's rules that need no screen. The window itself is tested in the packaged app, by {@code smoke-test.sh}. */
class SwtWindowTest {

    static final URI PAGE = URI.create("http://127.0.0.1:50123/?token=abc");

    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:50123/", "http://127.0.0.1:50123/#settings", "http://127.0.0.1:50123/?token=abc", "about:blank"})
    void theWindowShowsTheAppsOwnPages(String location) {
        assertTrue(SwtWindow.belongsToApp(PAGE, location));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:50124/", "https://127.0.0.1:50123/", "http://127.0.0.1:50123.example.com/",
        "http://127.0.0.1:50123@example.com/", "http://localhost:50123/", "https://example.com/", "file:///etc/hosts",
        "javascript:alert(1)", "data:text/html,hi", "not a url", ""})
    void theWindowShowsNothingElse(String location) {
        assertFalse(SwtWindow.belongsToApp(PAGE, location));
    }

    @Test
    void theWindowIsCenteredAndFitsSmallScreens() {
        assertEquals(new Rectangle(370, 165, 1180, 820), SwtWindow.initialBounds(new Rectangle(0, 25, 1920, 1100)));
        assertEquals(new Rectangle(0, 25, 1024, 700), SwtWindow.initialBounds(new Rectangle(0, 25, 1024, 700)));
        assertEquals(new Rectangle(-1550, 40, 1180, 820), SwtWindow.initialBounds(new Rectangle(-1920, 0, 1920, 900)),
            "a screen to the left of the main one");
    }

    @Test
    void onlyAnAppThatBringsItsWindowLibraryHasAWindow() throws Exception {
        assertNotSame(WindowToolkit.NONE, WindowToolkit.find(getClass().getClassLoader()));
        try (URLClassLoader plainJar = new URLClassLoader(new URL[0], null)) {
            assertSame(WindowToolkit.NONE, WindowToolkit.find(plainJar));
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX) // the only system that may lack what a window needs
    @DisabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
    @DisabledIfEnvironmentVariable(named = "WAYLAND_DISPLAY", matches = ".+")
    void withoutAScreenThereIsNoWindow() {
        assertEquals(Optional.empty(), WindowToolkit.find().open(new WindowToolkit.Host() {
            @Override
            public String language() {
                return "en";
            }

            @Override
            public Path webViewFolder() {
                return Path.of("webview");
            }

            @Override
            public boolean collecting() {
                return false;
            }

            @Override
            public void closing() { }
        }));
    }
}
