package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.config.AppConfig;
import io.github.efecaginyildirim.collector.config.ConfigException;
import io.github.efecaginyildirim.collector.config.ConfigLoader;
import io.github.efecaginyildirim.collector.credential.CredentialException;
import io.github.efecaginyildirim.collector.credential.CredentialStore;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * The desktop app's settings, stored as a UTF-8 properties file in the user's data directory.
 *
 * <p>Keys deliberately match the CLI configuration ({@code api.base-url}, {@code collection.monitor-ids}
 * …), so validation is shared with {@link ConfigLoader} and the same names appear in error
 * messages, the JSON API and the HTML form. A few keys exist only here: {@code ui.*},
 * {@code demo.*}, {@code schedule.enabled} and {@code updates.enabled}.
 *
 * <p>The API password goes to the credential store of the system, and the file only says which entry it is. The name of
 * the entry contains the server that the password was entered for, so that no other server can get it. Where there is
 * no store, or one that does not work, the password is in the file in plain text. The file is written with owner-only
 * permissions on POSIX systems, and {@code %APPDATA%} is private to the user on Windows. The password is never sent back
 * to the browser.
 *
 * <p>The system may ask the user to unlock its store. Nothing else has to wait for that: the settings can be read and
 * changed meanwhile.
 */
public final class SettingsStore {

    /** Operating modes. */
    public enum Mode {
        /** Collect from the built-in fake API with synthetic motors. */
        DEMO,
        /** Collect from the configured vendor API. */
        API
    }

    /** The random part of the name that the password has in the credential store; empty if it is not there. */
    static final String PASSWORD_ENTRY = "ui.password-entry";

    /** Whether the app may look for new versions. */
    static final String UPDATES = "updates.enabled";

    /** Whether the daily collection goes on after the window is closed. */
    static final String BACKGROUND = "ui.background";

    /** Every key the store accepts, in display order. */
    public static final List<String> KEYS = List.of(
        "ui.mode", "ui.language", "ui.colors", BACKGROUND, PASSWORD_ENTRY,
        "demo.monitors", "demo.history-days", "demo.seed", "demo.reference-time",
        "api.base-url", "api.username", "api.password", "api.max-concurrent-requests",
        "collection.plant-id", "collection.monitor-ids", "collection.initial-start-date",
        "collection.overlap", "collection.chunk",
        "schedule.enabled", "schedule.daily-time", "schedule.zone", UPDATES);

    /** Languages the browser UI is translated into; the first is the default. */
    public static final List<String> LANGUAGES = List.of("en", "fr");

    /** Colours of the UI: like the system's, or always light or dark; the first is the default. */
    public static final List<String> COLORS = List.of("system", "light", "dark");

    /** Keys managed by the app itself, not editable through {@link #update(Map)}. */
    static final Set<String> INTERNAL_KEYS = Set.of("demo.reference-time", PASSWORD_ENTRY);

    private static final String ENTER_AGAIN = "api.password must be entered again, because the base URL has changed";
    private static final System.Logger LOG = System.getLogger(SettingsStore.class.getName());

    private final Path file;
    private final ZoneId defaultZone;
    private final Optional<PasswordKeeper> keeper;

    /**
     * Settings with the password in their file.
     *
     * @param file        settings file; created on first save
     * @param defaultZone time zone proposed for the schedule until the user picks one
     */
    public SettingsStore(Path file, ZoneId defaultZone) {
        this(file, defaultZone, Optional.empty());
    }

    /**
     * @param file        settings file; created on first save
     * @param defaultZone time zone proposed for the schedule until the user picks one
     * @param credentials the credential store of the system, if it has one
     */
    public SettingsStore(Path file, ZoneId defaultZone, Optional<CredentialStore> credentials) {
        this.file = file;
        this.defaultZone = defaultZone;
        this.keeper = credentials.map(PasswordKeeper::new);
    }

    /**
     * @param dataDirectory the app's data folder
     * @param credentials   the credential store of the system, if it has one
     * @return the settings kept there
     */
    public static SettingsStore in(Path dataDirectory, Optional<CredentialStore> credentials) {
        return new SettingsStore(dataDirectory.resolve("settings.properties"), ZoneId.systemDefault(), credentials);
    }

    /** @return the settings file */
    public Path file() {
        return file;
    }

    /**
     * Reads the settings, filling in defaults for missing keys. If the password is in the credential store, only
     * {@link #password} has it.
     *
     * @return all {@link #KEYS} in display order
     */
    public synchronized Map<String, String> load() {
        Map<String, String> values = read();
        if (keeper.isEmpty()) {
            values.put(PASSWORD_ENTRY, ""); // nothing can read it, so the password has to be entered again
        }
        return values;
    }

    private Map<String, String> read() {
        Map<String, String> values = defaults();
        if (Files.exists(file)) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read " + file, e);
            }
            for (String key : KEYS) {
                String v = p.getProperty(key);
                if (v != null) {
                    values.put(key, v.strip());
                }
            }
        }
        return values;
    }

    /**
     * Reads the settings for display.
     *
     * @return the settings without the password; {@code api.password-set} says whether there is one, and
     *         {@code api.password-place} where it is or is going to be: {@code file}, or which credential store
     */
    public Map<String, String> forDisplay() {
        Map<String, String> s = load();
        boolean inStore = !s.remove(PASSWORD_ENTRY).isEmpty();
        boolean inFile = !s.put("api.password", "").isEmpty();
        s.put("api.password-set", String.valueOf(inStore || inFile));
        s.put("api.password-place", keeper.filter(k -> !inFile).map(k -> k.kind().name().toLowerCase(Locale.ROOT)).orElse("file"));
        return s;
    }

    /**
     * Validates and saves user changes, see {@link #merge}. A new password goes to the credential store first, and only
     * if that does not work, into the file.
     *
     * @param changes keys and new values; unknown and internal keys are rejected
     * @return problems found; empty if the settings were saved
     */
    public List<String> update(Map<String, String> changes) {
        List<String> problems = new ArrayList<>();
        Map<String, String> wanted = merge(changes, problems);
        if (!problems.isEmpty()) {
            return problems;
        }
        String address = wanted.get("api.base-url");
        boolean entered = !Optional.ofNullable(changes.get("api.password")).orElse("").isBlank();
        String entry = entered ? handOver(wanted) : "";
        if (entered && entry.isEmpty() && Thread.currentThread().isInterrupted()) { // the store did not refuse: no reason for plain text
            return List.of("api.password was not saved, because the app is closing");
        }
        Optional<String> unused = passwordName(address, entry);
        try {
            synchronized (this) {
                Map<String, String> before = load();
                Map<String, String> after = merge(changes, problems); // again: something else may have been saved meanwhile
                if (entered && !after.get("api.base-url").equals(address)) {
                    problems.add(ENTER_AGAIN);
                }
                if (problems.isEmpty()) {
                    if (!entry.isEmpty()) {
                        after.put("api.password", "");
                        after.put(PASSWORD_ENTRY, entry);
                    }
                    save(after);
                    unused = passwordName(before).filter(name -> !passwordName(after).equals(Optional.of(name)));
                }
            }
        } finally {
            unused.ifPresent(this::forget);
        }
        return problems;
    }

    /**
     * Moves a password that is still in the file, because an older version saved it, to the credential store. If that
     * does not work, the file stays as it is.
     */
    void movePassword() {
        Map<String, String> old = load();
        String entry = old.get("api.password").isEmpty() ? "" : handOver(old);
        if (entry.isEmpty()) {
            return;
        }
        Optional<String> unused = passwordName(old.get("api.base-url"), entry);
        try {
            synchronized (this) {
                Map<String, String> now = load();
                if (now.get("api.password").equals(old.get("api.password")) && now.get("api.base-url").equals(old.get("api.base-url"))) {
                    Optional<String> replaced = passwordName(now);
                    now.put("api.password", "");
                    now.put(PASSWORD_ENTRY, entry);
                    save(now);
                    unused = replaced;
                }
            }
        } catch (UncheckedIOException e) {
            LOG.log(System.Logger.Level.WARNING, "the password stays in the settings file", e);
        } finally {
            unused.ifPresent(this::forget);
        }
    }

    /**
     * The API password of these settings. If it is not among them but in the credential store, this can take a while.
     *
     * @param settings loaded or merged settings
     * @return the password
     * @throws CredentialException if the credential store does not give it, with a message for the user
     */
    public String password(Map<String, String> settings) {
        String inFile = settings.get("api.password");
        return passwordName(settings).filter(name -> inFile.isEmpty()).map(name -> keeper.orElseThrow().read(name)).orElse(inFile);
    }

    /** @return the entry that the credential store has for the password of these settings now; empty if it has none */
    private String handOver(Map<String, String> settings) {
        String entry = UUID.randomUUID().toString();
        String name = passwordName(settings.get("api.base-url"), entry).orElseThrow();
        return keeper.filter(k -> k.keep(name, settings.get("api.password"))).map(k -> entry).orElse("");
    }

    private void forget(String name) {
        keeper.orElseThrow().forget(name);
    }

    private static Optional<String> passwordName(Map<String, String> settings) {
        return passwordName(settings.get("api.base-url"), settings.get(PASSWORD_ENTRY));
    }

    /** @return what the password for this server is called in the credential store; empty without an entry */
    private static Optional<String> passwordName(String address, String entry) {
        return entry.isEmpty() ? Optional.empty() : Optional.of((origin(address) + " " + entry).strip());
    }

    /** @return scheme, host and port, which say where a password goes; empty if the address does not have them */
    private static String origin(String address) {
        try {
            URI uri = URI.create(address);
            return uri.getHost() == null ? "" : (uri.getScheme() + "://" + uri.getHost()
                + (uri.getPort() < 0 ? "" : ":" + uri.getPort())).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * Applies user changes to the saved settings, without saving them. Without an {@code api.password}
     * the saved one stays, so forms can leave the field blank, but only for the server it was entered for.
     *
     * @param changes  keys and new values; unknown and internal keys are rejected
     * @param problems receives what is wrong with the changed settings
     * @return the changed settings
     */
    synchronized Map<String, String> merge(Map<String, String> changes, List<String> problems) {
        Map<String, String> saved = load();
        Map<String, String> merged = new LinkedHashMap<>(saved);
        merged.put("api.password", "");
        changes.forEach((key, value) -> {
            if (!KEYS.contains(key) || INTERNAL_KEYS.contains(key)) {
                problems.add(key + " is not a setting");
            } else {
                merged.put(key, value == null ? "" : value.strip());
            }
        });
        boolean sameServer = sameServer(saved.get("api.base-url"), merged.get("api.base-url"));
        if (merged.get("api.password").isEmpty() && sameServer) {
            merged.put("api.password", saved.get("api.password"));
        } else {
            merged.put(PASSWORD_ENTRY, "");
        }
        if (problems.isEmpty()) {
            problems.addAll(validate(merged));
        }
        if (!sameServer && !(saved.get("api.password") + saved.get(PASSWORD_ENTRY)).isEmpty()) {
            problems.replaceAll(p -> p.startsWith("api.password is required") ? ENTER_AGAIN : p);
        }
        return merged;
    }

    /** @return whether two addresses have the same scheme, host and port */
    private static boolean sameServer(String a, String b) {
        try {
            return a.equals(b) || URI.create(a).resolve("/").equals(URI.create(b).resolve("/"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Saves the UI language on its own, so it can be switched even while other settings are
     * incomplete (for example API mode chosen but not yet configured).
     *
     * @param language one of {@link #LANGUAGES}
     * @return problems found; empty if the language was saved
     */
    public synchronized List<String> setLanguage(String language) {
        List<String> problems = checkLanguage(language);
        if (problems.isEmpty()) {
            put("ui.language", language);
        }
        return problems;
    }

    /**
     * Sets an internal value such as the demo reference time, without validation.
     *
     * @param key   one of {@link #KEYS}
     * @param value the value
     */
    synchronized void put(String key, String value) {
        if (!KEYS.contains(key)) {
            throw new IllegalArgumentException("unknown key " + key);
        }
        Map<String, String> merged = load();
        merged.put(key, value);
        save(merged);
    }

    /**
     * @param settings loaded settings
     * @return the mode they select
     */
    public static Mode mode(Map<String, String> settings) {
        return "api".equalsIgnoreCase(settings.get("ui.mode")) ? Mode.API : Mode.DEMO;
    }

    /**
     * Builds the collector configuration for API mode. If the password is in the credential store, the one in the
     * configuration only stands for it, and {@link #password} has the real one.
     *
     * @param settings loaded settings
     * @return the validated configuration
     * @throws ConfigException if the API settings are incomplete or invalid
     */
    public static AppConfig apiConfig(Map<String, String> settings) {
        Properties p = new Properties();
        settings.forEach((k, v) -> {
            if (!v.isEmpty() && !k.equals("schedule.enabled") // only the app itself knows that one
                && (k.startsWith("api.") || k.startsWith("collection.") || k.startsWith("schedule."))) {
                p.setProperty(k, v);
            }
        });
        if (!settings.getOrDefault(PASSWORD_ENTRY, "").isEmpty()) {
            p.setProperty("api.password", "(in the credential store)");
        }
        return ConfigLoader.fromProperties(p, Map.of());
    }

    /**
     * Checks a complete set of settings.
     *
     * @param s all settings
     * @return problems, each starting with the offending key
     */
    static List<String> validate(Map<String, String> s) {
        List<String> problems = new ArrayList<>();
        String mode = s.getOrDefault("ui.mode", "");
        if (!mode.equals("demo") && !mode.equals("api")) {
            problems.add("ui.mode must be 'demo' or 'api'");
        }
        problems.addAll(checkLanguage(s.getOrDefault("ui.language", "")));
        if (!COLORS.contains(s.getOrDefault("ui.colors", ""))) {
            problems.add("ui.colors must be 'system', 'light' or 'dark'");
        }
        checkInt(s, "demo.monitors", 1, 100, problems);
        checkInt(s, "demo.history-days", 1, 3650, problems);
        try {
            Long.parseLong(s.getOrDefault("demo.seed", ""));
        } catch (NumberFormatException e) {
            problems.add("demo.seed must be an integer");
        }
        for (String key : List.of("schedule.enabled", UPDATES, BACKGROUND)) {
            if (!List.of("true", "false").contains(s.getOrDefault(key, ""))) {
                problems.add(key + " must be true or false");
            }
        }
        try {
            LocalTime.parse(s.getOrDefault("schedule.daily-time", ""));
        } catch (DateTimeException e) {
            problems.add("schedule.daily-time must look like 09:00");
        }
        try {
            ZoneId.of(s.getOrDefault("schedule.zone", ""));
        } catch (DateTimeException e) {
            problems.add("schedule.zone is not a known time zone");
        }
        if (mode.equals("api")) {
            try {
                apiConfig(s);
            } catch (ConfigException e) {
                problems.addAll(e.problems());
            }
        }
        return problems;
    }

    private static List<String> checkLanguage(String language) {
        return LANGUAGES.contains(language) ? List.of() : List.of("ui.language must be 'en' or 'fr'");
    }

    private static void checkInt(Map<String, String> s, String key, int min, int max, List<String> problems) {
        try {
            int v = Integer.parseInt(s.getOrDefault(key, ""));
            if (v < min || v > max) {
                problems.add(key + " must be between " + min + " and " + max);
            }
        } catch (NumberFormatException e) {
            problems.add(key + " must be an integer");
        }
    }

    private Map<String, String> defaults() {
        Map<String, String> d = new LinkedHashMap<>();
        for (String key : KEYS) {
            d.put(key, "");
        }
        d.put("ui.mode", "demo");
        d.put("ui.language", LANGUAGES.get(0));
        d.put("ui.colors", COLORS.get(0));
        d.put("demo.monitors", "6");
        d.put("demo.history-days", "90");
        d.put("demo.seed", "42");
        d.put("api.max-concurrent-requests", "8");
        d.put("collection.overlap", "P3D");
        d.put("collection.chunk", "P30D");
        d.put("schedule.enabled", "false");
        d.put(UPDATES, "false");
        d.put(BACKGROUND, "false");
        d.put("schedule.daily-time", "09:00");
        d.put("schedule.zone", defaultZone.getId());
        return d;
    }

    private void save(Map<String, String> values) {
        try {
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path temp = Files.createTempFile(dir, ".settings-", ".tmp");
            try {
                restrictToOwner(temp);
                Properties p = new Properties();
                values.forEach(p::setProperty);
                if (keeper.isEmpty()) { // the next start may have the store again
                    Map<String, String> saved = read();
                    boolean sameServer = sameServer(saved.get("api.base-url"), values.get("api.base-url"));
                    p.setProperty(PASSWORD_ENTRY, sameServer ? saved.get(PASSWORD_ENTRY) : "");
                }
                try (Writer w = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                    p.store(w, "Sensor Data Collector settings"
                        + (values.get("api.password").isEmpty() ? "" : " - contains the API password, keep private"));
                }
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    /** Owner read/write only, where the file system supports POSIX permissions. */
    static void restrictToOwner(Path path) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
        }
    }
}
