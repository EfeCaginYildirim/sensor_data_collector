package io.github.efecaginyildirim.collector.window;

import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

/**
 * The app's own window, which shows the local web UI.
 *
 * <p>{@link #runUntilClosed()} belongs to the thread that opened the window. Every other method may
 * be called from any thread, and does nothing once the window is closed.
 */
public interface AppWindow {

    /**
     * Loads the UI into the window.
     *
     * @param link a link of the server, which signs the window in
     */
    void show(URI link);

    /** Handles input and repaints until the window is closed. */
    void runUntilClosed();

    /** Tells the window to look again which colours the user wants; the page changes its own. */
    void colorsChanged();

    /** Brings the window in front of the other apps, restoring it if it is minimized. */
    void toFront();

    /**
     * Opens a page in the browser of the user, because the window shows only the app's own.
     *
     * @param page the address
     */
    void openInBrowser(URI page);

    /**
     * Asks the user where to save a file, and waits for the answer.
     *
     * @param suggestedName file name offered in the dialog
     * @return the chosen file, or empty if the user cancelled or the window was closed
     */
    Optional<Path> chooseSaveFile(String suggestedName);

    /** Closes the window like its close button does: it asks first if a collection is running. */
    void requestClose();

    /** Closes the window without asking. */
    void close();

    /**
     * Shows an error message and closes the window when the user has read it.
     *
     * @param message what went wrong
     */
    void fail(String message);
}
