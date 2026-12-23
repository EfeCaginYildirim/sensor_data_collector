package io.github.efecaginyildirim.collector.window;

import org.eclipse.swt.graphics.Rectangle;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;

/**
 * Size and place of the window, kept in a file for the next start.
 *
 * @param bounds    where the window is while it does not fill the screen
 * @param maximized whether it fills the screen
 */
record WindowPlace(Rectangle bounds, boolean maximized) {

    /** @return a comfortable size in the middle of the screen, or all of a small one */
    static WindowPlace initial(Rectangle screen) {
        int width = Math.min(1180, screen.width);
        int height = Math.min(820, screen.height);
        return new WindowPlace(new Rectangle(screen.x + (screen.width - width) / 2, screen.y + (screen.height - height) / 2,
            width, height), false);
    }

    /** @return the place in the file; empty before the first start, or if the file is damaged */
    static Optional<WindowPlace> load(Path file) {
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(file)) {
            p.load(in);
            Rectangle bounds = new Rectangle(number(p, "x"), number(p, "y"), number(p, "width"), number(p, "height"));
            return Optional.of(new WindowPlace(bounds, Boolean.parseBoolean(p.getProperty("maximized"))));
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static int number(Properties p, String key) {
        return Integer.parseInt(p.getProperty(key));
    }

    void save(Path file) throws IOException {
        Files.writeString(file, String.format(Locale.ROOT, """
            x=%d
            y=%d
            width=%d
            height=%d
            maximized=%b
            """, bounds.x, bounds.y, bounds.width, bounds.height, maximized));
    }

    /**
     * @param screens the screens that are there now, which may not be those of the last time
     * @return the nearest place at which all of the window is on one of them
     */
    WindowPlace on(List<Rectangle> screens) {
        Rectangle screen = Collections.max(screens, Comparator.comparingInt(this::visiblePart));
        int width = Math.min(bounds.width, screen.width);
        int height = Math.min(bounds.height, screen.height);
        return new WindowPlace(new Rectangle(Math.clamp(bounds.x, screen.x, screen.x + screen.width - width),
            Math.clamp(bounds.y, screen.y, screen.y + screen.height - height), width, height), maximized);
    }

    private int visiblePart(Rectangle screen) {
        Rectangle part = screen.intersection(bounds);
        return part.width * part.height;
    }
}
