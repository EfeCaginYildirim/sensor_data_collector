package io.github.efecaginyildirim.collector.window;

import java.nio.file.Path;
import java.util.Optional;

/** Opens the app's window. */
@FunctionalInterface
public interface WindowToolkit {

    /** The app behind the window. The window calls it on its own thread. */
    interface Host {

        /** @return language for the window's own texts, {@code en} or {@code fr} */
        String language();

        /** @return folder for the web view's cache, on systems where the app may choose one; created when needed */
        Path webViewFolder();

        /** @return whether a collection is running, so that the window asks before it closes */
        boolean collecting();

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
     * @return the open window, which belongs to the calling thread
     */
    AppWindow open(Host host);

    /**
     * @return the native window of the desktop packages; empty when the app runs from its plain jar,
     *         which works on every system because it brings no native window library
     */
    static Optional<WindowToolkit> find() {
        return find(WindowToolkit.class.getClassLoader());
    }

    /** Looks for the library with a given class loader; separated from {@link #find()} for testing. */
    static Optional<WindowToolkit> find(ClassLoader classes) {
        try {
            Class.forName("org.eclipse.swt.widgets.Display", false, classes);
            return Optional.of(SwtWindow::open);
        } catch (ClassNotFoundException e) {
            return Optional.empty();
        }
    }
}
