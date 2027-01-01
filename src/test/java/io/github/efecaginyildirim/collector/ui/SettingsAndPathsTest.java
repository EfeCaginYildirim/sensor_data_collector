package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.config.AppConfig;
import io.github.efecaginyildirim.collector.ui.SingleInstance.Acquired;
import io.github.efecaginyildirim.collector.ui.SingleInstance.AlreadyRunning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SettingsAndPathsTest {

    static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    // ─── AppPaths ────────────────────────────────────────────────────────────────

    @Test
    void dataDirectoryFollowsPlatformConventions() {
        assertEquals(Path.of("C:\\Users\\efe\\AppData\\Roaming", "SensorDataCollector"),
            AppPaths.dataDirectory("Windows 11", Map.of("APPDATA", "C:\\Users\\efe\\AppData\\Roaming"), "C:\\Users\\efe"));
        assertEquals(Path.of("/home/efe", "AppData", "Roaming", "SensorDataCollector"),
            AppPaths.dataDirectory("Windows 10", Map.of(), "/home/efe"), "fallback without APPDATA");
        assertEquals(Path.of("/Users/efe/Library/Application Support/SensorDataCollector"),
            AppPaths.dataDirectory("Mac OS X", Map.of(), "/Users/efe"));
        assertEquals(Path.of("/home/efe/.local/share/sensor-data-collector"),
            AppPaths.dataDirectory("Linux", Map.of(), "/home/efe"));
        assertEquals(Path.of("/data/sensor-data-collector"),
            AppPaths.dataDirectory("Linux", Map.of("XDG_DATA_HOME", "/data"), "/home/efe"));
    }

    @Test
    void browserIsOpenedWithThePlatformOpenerAndNeverThroughAShell() {
        String url = "http://127.0.0.1:5000/?token=a-b_c";
        assertEquals(List.of("rundll32", "url.dll,FileProtocolHandler", url), Browser.command("Windows 11", url));
        assertEquals(List.of("open", url), Browser.command("Mac OS X", url));
        assertEquals(List.of("xdg-open", url), Browser.command("Linux", url));
        assertThrows(IllegalArgumentException.class, () -> Browser.open(URI.create("file:///etc/passwd")));
    }

    // ─── SettingsStore ───────────────────────────────────────────────────────────

    @Test
    void defaultsStartInDemoModeWithTheSystemZone(@TempDir Path dir) {
        Map<String, String> s = new SettingsStore(dir.resolve("settings.properties"), PARIS).load();
        assertEquals(SettingsStore.KEYS, List.copyOf(s.keySet()));
        assertEquals(SettingsStore.Mode.DEMO, SettingsStore.mode(s));
        assertEquals("Europe/Paris", s.get("schedule.zone"));
        assertEquals("false", s.get("schedule.enabled"));
        assertEquals("false", s.get("updates.enabled"), "the user has to agree first");
        assertEquals("false", s.get("ui.background"), "closing the window ends the app");
        assertTrue(SettingsStore.validate(s).isEmpty(), "defaults are valid");
    }

    @Test
    void validChangesAreSavedAndSurviveARestart(@TempDir Path dir) {
        Path file = dir.resolve("nested/settings.properties");
        SettingsStore store = new SettingsStore(file, PARIS);

        assertEquals(List.of(), store.update(apiSettings("s3cret-žłΩ")));

        Map<String, String> reloaded = new SettingsStore(file, PARIS).load();
        assertEquals("api", reloaded.get("ui.mode"));
        assertEquals("s3cret-žłΩ", reloaded.get("api.password"), "password is saved, UTF-8 intact");
        AppConfig config = SettingsStore.apiConfig(reloaded);
        assertEquals(List.of(1001, 1002), config.collection().monitorIds());
        assertEquals(ZoneId.of("Europe/Istanbul"), config.schedule().zone());
    }

    @Test
    void anEmptyPasswordKeepsTheSavedOne(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        store.update(apiSettings("first"));

        assertEquals(List.of(), store.update(Map.of("api.password", "", "api.username", "other")));

        assertEquals("first", store.load().get("api.password"));
        assertEquals("other", store.load().get("api.username"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.example.com/v2", "https://API.example.com/v1/"})
    void anotherPathOnTheSameServerKeepsThePassword(String address, @TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        store.update(apiSettings("first"));

        assertEquals(List.of(), store.update(Map.of("api.base-url", address, "api.password", "")));

        assertEquals("first", store.load().get("api.password"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.example.org/v1", "http://api.example.com/v1", "https://api.example.com:8443/v1",
        "https://api.example.com@evil.example/v1"})
    void aDifferentServerNeedsThePasswordAgain(String address, @TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        store.update(apiSettings("first"));

        assertEquals(List.of("api.password must be entered again, because the base URL has changed"),
            store.update(Map.of("api.base-url", address, "api.password", "")));
        assertEquals("https://api.example.com/v1", store.load().get("api.base-url"));

        assertEquals(List.of(), store.update(Map.of("api.base-url", address, "api.password", "first")), "it may be the same one");
        assertEquals(address, store.load().get("api.base-url"));
    }

    @Test
    void aMistypedAddressCanBeCorrectedWithoutThePassword(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        store.update(apiSettings("first"));

        assertEquals(List.of("api.base-url='api.example.com/v1' is invalid: must be an absolute http(s) URL",
            "api.password must be entered again, because the base URL has changed"),
            store.update(Map.of("api.base-url", "api.example.com/v1", "api.password", "")));

        assertEquals(List.of(), store.update(Map.of("api.base-url", "https://api.example.com/v1", "api.password", "")));
        assertEquals("first", store.load().get("api.password"));
    }

    @Test
    void theDemoIsNoWayAroundThat(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        store.update(apiSettings("first"));

        assertEquals(List.of(), store.update(Map.of("ui.mode", "demo", "api.base-url", "not checked in the demo")));

        List<String> problems = store.update(Map.of("ui.mode", "api", "api.base-url", "https://api.example.org/v1"));
        assertEquals(List.of("api.password is required (or set SDC_API_PASSWORD)"), problems);
    }

    @Test
    void anAddressThatStaysTheSameKeepsThePasswordEvenIfItIsInvalid(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        store.update(Map.of("api.base-url", "no address", "api.password", "first"));

        assertEquals(List.of(), store.update(Map.of("api.base-url", "no address", "api.password", "", "demo.monitors", "4")));

        assertEquals("first", store.load().get("api.password"));
    }

    @Test
    void invalidChangesAreRejectedAndNothingIsSaved(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        Map<String, String> bad = new LinkedHashMap<>(apiSettings("pw"));
        bad.put("api.base-url", "not a url");
        bad.put("collection.monitor-ids", "1,x");
        bad.put("schedule.zone", "Mars/Olympus");
        bad.put("demo.monitors", "0");

        List<String> problems = store.update(bad);

        assertTrue(problems.stream().anyMatch(p -> p.startsWith("api.base-url")), problems::toString);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("collection.monitor-ids")), problems::toString);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("schedule.zone")), problems::toString);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("demo.monitors")), problems::toString);
        assertFalse(Files.exists(dir.resolve("s.properties")));
    }

    @ParameterizedTest
    @CsvSource({
        "demo.monitors,       many,    demo.monitors must be an integer",
        "demo.monitors,       101,     demo.monitors must be between 1 and 100",
        "demo.history-days,   0,       demo.history-days must be between 1 and 3650",
        "demo.seed,           lucky,   demo.seed must be an integer",
        "schedule.enabled,    maybe,   schedule.enabled must be true or false",
        "updates.enabled,     maybe,   updates.enabled must be true or false",
        "ui.background,       maybe,   ui.background must be true or false",
        "schedule.daily-time, 25:00,   schedule.daily-time must look like 09:00",
        "ui.language,         de,      ui.language must be 'en' or 'fr'",
        "ui.colors,           pink,    'ui.colors must be ''system'', ''light'' or ''dark'''"})
    void aProblemSaysWhatTheValueMustLookLike(String key, String value, String problem, @TempDir Path dir) {
        assertEquals(List.of(problem), new SettingsStore(dir.resolve("s.properties"), PARIS).update(Map.of(key, value)));
    }

    @Test
    void unknownAndInternalKeysCannotBeSet(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        assertEquals(List.of("db.url is not a setting"), store.update(Map.of("db.url", "jdbc:h2:mem:x")));
        assertEquals(List.of("demo.reference-time is not a setting"), store.update(Map.of("demo.reference-time", "x")));
    }

    @Test
    void demoModeDoesNotRequireApiSettings(@TempDir Path dir) {
        SettingsStore store = new SettingsStore(dir.resolve("s.properties"), PARIS);
        assertEquals(List.of(), store.update(Map.of("ui.mode", "demo", "demo.monitors", "3")));
        assertEquals(List.of("ui.mode must be 'demo' or 'api'"), store.update(Map.of("ui.mode", "cloud")));
    }

    @Test
    void languageIsEnglishUntilChangedAndCanBeSavedOnItsOwn(@TempDir Path dir) {
        Path file = dir.resolve("s.properties");
        SettingsStore store = new SettingsStore(file, PARIS);
        assertEquals("en", store.load().get("ui.language"));

        assertEquals(List.of(), store.setLanguage("fr"));
        assertEquals("fr", new SettingsStore(file, PARIS).load().get("ui.language"), "survives a restart");

        assertEquals(List.of("ui.language must be 'en' or 'fr'"), store.setLanguage("de"));
        assertEquals(List.of("ui.language must be 'en' or 'fr'"), store.update(Map.of("ui.language", "tr")));
        assertEquals("fr", store.load().get("ui.language"));
    }

    @Test
    void languageCanBeSavedEvenWhenOtherSettingsAreIncomplete(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("s.properties");
        Files.writeString(file, "ui.mode=api\n", StandardCharsets.UTF_8);
        SettingsStore store = new SettingsStore(file, PARIS);

        assertEquals(List.of(), store.setLanguage("fr"));
        assertEquals("fr", store.load().get("ui.language"));
        assertEquals("api", store.load().get("ui.mode"), "other settings are untouched");
    }

    @Test
    void settingsFileIsPrivateToTheUser(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("s.properties");
        new SettingsStore(file, PARIS).update(apiSettings("pw"));
        PosixFileAttributeView posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (posix != null) {
            assertEquals("rw-------", PosixFilePermissions.toString(posix.readAttributes().permissions()));
        }
        try (var files = Files.list(dir)) {
            assertEquals(1, files.count(), "no temporary files left behind");
        }
    }

    // ─── SingleInstance ──────────────────────────────────────────────────────────

    @Test
    void aSecondLaunchFindsTheFirstInstance(@TempDir Path dir) throws Exception {
        SingleInstance.Acquisition first = SingleInstance.acquire(dir);
        Acquired acquired = assertInstanceOf(Acquired.class, first);

        AlreadyRunning beforePublish = assertInstanceOf(AlreadyRunning.class, SingleInstance.acquire(dir));
        assertTrue(beforePublish.address().isEmpty());

        URI url = URI.create("http://127.0.0.1:51234/?token=abc");
        acquired.instance().publish(url);
        AlreadyRunning running = assertInstanceOf(AlreadyRunning.class, SingleInstance.acquire(dir));
        assertEquals(url, running.address().orElseThrow());

        acquired.instance().close();
        assertFalse(Files.exists(dir.resolve("instance.url")));
        Acquired again = assertInstanceOf(Acquired.class, SingleInstance.acquire(dir), "the lock is released on close");
        again.instance().close();
    }

    @Test
    void olderVersionsPublishALinkAndMustNotFindOne(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("instance.url");
        URI link = URI.create("http://127.0.0.1:51234/?token=abc");
        try (SingleInstance first = assertInstanceOf(Acquired.class, SingleInstance.acquire(dir)).instance()) {
            Files.writeString(file, link.toString()); // as version 2.0.2 does
            assertEquals(link, assertInstanceOf(AlreadyRunning.class, SingleInstance.acquire(dir)).address().orElseThrow());

            first.publish(link);
            assertThrows(IllegalArgumentException.class, () -> URI.create(Files.readString(file).strip()),
                "version 2.0.2 would open it in the browser, with the secret of the session");
        }
    }

    static Map<String, String> apiSettings(String password) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("ui.mode", "api");
        m.put("api.base-url", "https://api.example.com/v1");
        m.put("api.username", "efe");
        m.put("api.password", password);
        m.put("collection.plant-id", "1");
        m.put("collection.monitor-ids", "1001, 1002");
        m.put("collection.initial-start-date", "2025-01-01");
        m.put("schedule.zone", "Europe/Istanbul");
        return m;
    }
}
