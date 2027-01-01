package io.github.efecaginyildirim.collector.window;

import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

/** Opens the app's window. */
@FunctionalInterface
public interface WindowToolkit {

    /** Opens no window: the UI goes to the browser. */
    WindowToolkit NONE = host -> Optional.empty();

    /** The app behind the window. The window calls it on its own thread. */
    interface Host {

        /** @return language for the window's own texts, {@code en} or {@code fr} */
        String language();

        /** @return colours the user wants, {@code system}, {@code light} or {@code dark} */
        String colors();

        /** @return folder for the web view's cache, on systems where the app may choose one; created when needed */
        Path webViewFolder();

        /** @return file in which the window keeps its size and place for the next start */
        Path placeFile();

        /** @return whether a collection is running, so that the window asks before it closes */
        boolean collecting();

        /** @return a link that signs the window in once more, when it comes back from the background */
        URI newLink();

        /**
         * @return what the app's icon says after the window is closed, if the user wants the app to go on then;
         *         empty if closing the window ends it
         */
        Optional<Background> background();

        /**
         * Closes everything behind the window. The window calls this before it is gone, because the
         * operating system may end the process right after that. Calling it again has no effect.
         */
        void closing();
    }

    /**
     * Opens an empty window; the page follows with {@link AppWindow#show}.
     *
     * @param host the app behind the window
     * @return the open window, which belongs to the calling thread; empty if this system cannot show one
     */
    Optional<AppWindow> open(Host host);

    /**
     * @return the native window of the desktop packages, or {@link #NONE} when the app runs from its plain
     *         jar, which works on every system because it brings no native window library
     */
    static WindowToolkit find() {
        return find(WindowToolkit.class.getClassLoader());
    }

    /** Looks for the library with a given class loader; separated from {@link #find()} for testing. */
    static WindowToolkit find(ClassLoader classes) {
        try {
            Class.forName("org.eclipse.swt.widgets.Display", false, classes);
            return SwtWindow::open;
        } catch (ClassNotFoundException e) {
            return NONE;
        }
    }
}
