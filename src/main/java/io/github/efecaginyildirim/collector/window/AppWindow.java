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

    /** Brings the window in front of the other apps, also if it is minimized or the app is in the background. */
    void toFront();

    /** @return whether the user has closed the window and the app goes on without it */
    boolean inBackground();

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

    /** Ends the app, also where the close button only puts it into the background; asks first if a collection is running. */
    void requestClose();

    /** Ends the app without asking. */
    void close();

    /**
     * Shows an error message and closes the window when the user has read it.
     *
     * @param message what went wrong
     */
    void fail(String message);
}
