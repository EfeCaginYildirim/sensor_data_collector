package io.github.efecaginyildirim.collector.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    @ParameterizedTest
    @CsvSource({ // goes on, dialog, icons, full screen, in background
        "false, false, true,  false, false, QUIT",
        "false, false, false, false, false, QUIT",
        "false, false, true,  true,  false, QUIT",
        "true,  false, true,  false, false, HIDE",
        "true,  false, true,  true,  false, LEAVE_FULL_SCREEN",
        "true,  false, true,  false, true,  STAY",
        "true,  false, false, false, false, MINIMIZE",
        "true,  false, false, true,  false, MINIMIZE",
        "true,  false, false, false, true,  QUIT",
        "true,  true,  true,  false, false, STAY",
        "false, true,  false, false, false, STAY"})
    void whatTheCloseButtonDoes(boolean goesOn, boolean dialog, boolean icons, boolean fullScreen, boolean inBackground,
                                SwtWindow.OnClose expected) {
        assertEquals(expected, SwtWindow.onClose(goesOn, dialog, icons, fullScreen, inBackground));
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
            public String colors() {
                return "system";
            }

            @Override
            public Path webViewFolder() {
                return Path.of("webview");
            }

            @Override
            public Path placeFile() {
                return Path.of("window.properties");
            }

            @Override
            public boolean collecting() {
                return false;
            }

            @Override
            public URI newLink() {
                return PAGE;
            }

            @Override
            public Optional<Background> background() {
                return Optional.empty();
            }

            @Override
            public void closing() { }
        }));
    }
}
