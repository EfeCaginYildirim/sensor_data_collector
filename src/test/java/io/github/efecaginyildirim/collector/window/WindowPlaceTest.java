package io.github.efecaginyildirim.collector.window;

import org.eclipse.swt.graphics.Rectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WindowPlaceTest {

    static final Rectangle SCREEN = new Rectangle(0, 25, 1920, 1055);
    static final Rectangle LEFT_OF_IT = new Rectangle(-1440, 0, 1440, 900);

    @TempDir
    Path dir;

    @Test
    void theFirstWindowIsCenteredAndFitsSmallScreens() {
        assertEquals(place(370, 142, 1180, 820), WindowPlace.initial(SCREEN));
        assertEquals(place(-1310, 40, 1180, 820), WindowPlace.initial(LEFT_OF_IT));
        assertEquals(place(0, 25, 1024, 700), WindowPlace.initial(new Rectangle(0, 25, 1024, 700)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theNextWindowIsWhereTheLastOneWas(boolean maximized) throws IOException {
        Path file = dir.resolve("window.properties");
        WindowPlace left = new WindowPlace(new Rectangle(-1400, 30, 900, 640), maximized);

        left.save(file);

        assertEquals(Optional.of(left), WindowPlace.load(file));
        assertEquals(left, left.on(List.of(SCREEN, LEFT_OF_IT)));
    }

    @Test
    void aWindowWhoseScreenIsGoneMovesToOneThatIsThere() {
        assertEquals(place(0, 30, 900, 640), place(-1400, 30, 900, 640).on(List.of(SCREEN)));
        assertEquals(place(1020, 440, 900, 640), place(2500, 1500, 900, 640).on(List.of(SCREEN)));
    }

    @Test
    void aWindowThatIsTooLargeForTheScreenShrinks() {
        assertEquals(place(0, 25, 1920, 1055), place(100, 100, 3000, 2000).on(List.of(SCREEN)));
    }

    @Test
    void aWindowOnTwoScreensGoesToTheOneThatShowsMoreOfIt() {
        assertEquals(place(-900, 100, 900, 640), place(-600, 100, 900, 640).on(List.of(SCREEN, LEFT_OF_IT)));
        assertEquals(place(0, 100, 900, 640), place(-300, 100, 900, 640).on(List.of(LEFT_OF_IT, SCREEN)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x=1", "x=1\ny=2\nwidth=wide\nheight=640", "x=1\ny=2\nwidth=99999999999\nheight=640", "x=\\u00zz"})
    void aDamagedFileCountsAsNone(String content) throws IOException {
        assertEquals(Optional.empty(), WindowPlace.load(Files.writeString(dir.resolve("window.properties"), content)));
    }

    @Test
    void beforeTheFirstStartThereIsNoFile() {
        assertEquals(Optional.empty(), WindowPlace.load(dir.resolve("window.properties")));
    }

    private static WindowPlace place(int x, int y, int width, int height) {
        return new WindowPlace(new Rectangle(x, y, width, height), false);
    }
}
