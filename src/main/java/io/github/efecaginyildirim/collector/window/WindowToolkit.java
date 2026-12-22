package io.github.efecaginyildirim.collector.window;

/** Opens the app's window. */
@FunctionalInterface
public interface WindowToolkit {

    /** The app behind the window. The window calls it on its own thread. */
    interface Host {

        /** @return language for the window's own texts, {@code en} or {@code fr} */
        String language();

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
}
