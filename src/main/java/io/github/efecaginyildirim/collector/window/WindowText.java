package io.github.efecaginyildirim.collector.window;

import java.util.Locale;

/** Texts of the window itself, in the two languages of the UI. The page inside it has its own, in {@code i18n.js}. */
public enum WindowText {

    /** Arguments: what went wrong, the log folder. */
    START_FAILED(
        "Sensor Data Collector could not start.\n\n%s\n\nDetails are in the log files in %s",
        "Sensor Data Collector n'a pas pu démarrer.\n\n%s\n\nLes détails se trouvent dans les journaux du dossier %s"),
    NOT_RESPONDING(
        "It is already open but does not respond. End the running app, then try again.",
        "L'application est déjà ouverte mais ne répond pas. Arrêtez-la, puis réessayez.");

    private final String english;
    private final String french;

    WindowText(String english, String french) {
        this.english = english;
        this.french = french;
    }

    /**
     * @param language {@code en} or {@code fr}
     * @param args     values for the placeholders
     * @return the text in that language
     */
    public String in(String language, Object... args) {
        return String.format(Locale.ROOT, language.equals("fr") ? french : english, args);
    }
}
