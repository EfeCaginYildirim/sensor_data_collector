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
        "L'application est déjà ouverte mais ne répond pas. Arrêtez-la, puis réessayez."),
    NO_WEB_VIEW(
        "Sensor Data Collector needs Microsoft Edge WebView2 to show its window, and this computer does not have it. Install it, then start the app again.",
        "Sensor Data Collector a besoin de Microsoft Edge WebView2 pour afficher sa fenêtre, et cet ordinateur ne l'a pas. Installez-le, puis relancez l'application."),
    DOWNLOAD("Download", "Télécharger"),
    /** Argument: what went wrong. */
    WEB_VIEW_FAILED(
        "Sensor Data Collector could not show its window.\n\n%s",
        "Sensor Data Collector n'a pas pu afficher sa fenêtre.\n\n%s"),

    QUIT_WHILE_COLLECTING(
        "A collection is still running. If you quit now, the monitors collected so far are kept and the next collection fetches the rest.",
        "Une collecte est en cours. Si vous quittez maintenant, les capteurs déjà collectés sont conservés et la prochaine collecte récupère le reste."),
    QUIT("Quit", "Quitter"),
    CANCEL("Cancel", "Annuler"),

    /** Argument of this one and the next: the time of day. */
    NEXT_TODAY("Next collection today at %s", "Prochaine collecte aujourd'hui à %s"),
    NEXT_TOMORROW("Next collection tomorrow at %s", "Prochaine collecte demain à %s"),
    LAST_COMPLETE("Last collection: complete", "Dernière collecte : complète"),
    LAST_INCOMPLETE("Last collection: incomplete", "Dernière collecte : incomplète"),
    LAST_FAILED("Last collection: failed", "Dernière collecte : échouée"),
    STILL_RUNNING(
        "Sensor Data Collector is still running and collects every day. Use its icon to open or quit it.",
        "Sensor Data Collector reste actif et collecte chaque jour. Son icône permet de l'ouvrir ou de le quitter."),
    OPEN_APP("Open %s", "Ouvrir %s"),

    SAVE_DATASET("Save dataset", "Enregistrer le jeu de données"),
    CSV_FILES("CSV files", "Fichiers CSV"),

    /** This and the other commands of the app menu take the app's name as their argument. */
    ABOUT("About %s", "À propos de %s"),
    /** Arguments: the app's name and its version. */
    ABOUT_TEXT(
        "%s %s\n\nCollects condition-monitoring data and exports it as CSV.",
        "%s %s\n\nCollecte des données de surveillance vibratoire et les exporte en CSV."),
    SETTINGS("Settings…", "Paramètres…"),
    HIDE("Hide %s", "Masquer %s"),
    HIDE_OTHERS("Hide Others", "Masquer les autres"),
    SHOW_ALL("Show All", "Tout afficher"),
    QUIT_APP("Quit %s", "Quitter %s"),
    WINDOW("Window", "Fenêtre"),
    MINIMIZE("Minimize", "Placer dans le Dock"),
    CLOSE("Close", "Fermer");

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
