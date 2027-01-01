package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.credential.CredentialException;
import io.github.efecaginyildirim.collector.credential.CredentialStore;
import io.github.efecaginyildirim.collector.credential.FakeCredentialStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** Where the settings keep the API password: in the credential store of the system, or in their file if that does not work. */
class SettingsPasswordTest {

    static final String UNREADABLE = "the password could not be read from the macOS Keychain; try again, or enter it again in the settings";

    @TempDir
    Path dir;
    Path file;
    final FakeCredentialStore keychain = new FakeCredentialStore();
    SettingsStore settings;

    @BeforeEach
    void open() {
        file = dir.resolve("settings.properties");
        settings = open(Optional.of(keychain));
    }

    private SettingsStore open(Optional<CredentialStore> store) {
        return new SettingsStore(file, SettingsAndPathsTest.PARIS, store);
    }

    private static Map<String, String> enter(String password) {
        return SettingsAndPathsTest.apiSettings(password);
    }

    private String savedPassword() {
        return settings.password(settings.load());
    }

    // ─── Saving ──────────────────────────────────────────────────────────────────

    @Test
    void aPasswordGoesToTheStoreAndNotIntoTheFile() throws Exception {
        assertEquals(List.of(), settings.update(enter("s3cret-Ω")));

        assertFalse(Files.readString(file).contains("s3cret"), Files.readString(file));
        assertEquals("", settings.load().get("api.password"));
        assertEquals(List.of("s3cret-Ω"), List.copyOf(keychain.entries.values()));
        String name = keychain.entries.keySet().iterator().next();
        assertTrue(name.startsWith("https://api.example.com "), "so that people can tell what it is for: " + name);

        settings = open(Optional.of(keychain));
        assertEquals("s3cret-Ω", savedPassword(), "survives a restart");
        assertEquals(List.of(), SettingsStore.validate(settings.load()), "nothing is missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {"refuses", "forgets", "cuts off"})
    void aStoreThatDoesNotWorkLeavesThePasswordInTheFile(String failure) throws Exception {
        breakTheStore(failure);

        assertEquals(List.of(), settings.update(enter("s3cret")));

        assertTrue(Files.readString(file).contains("api.password=s3cret"));
        assertEquals("s3cret", savedPassword());
        assertEquals("file", settings.forDisplay().get("api.password-place"));
        assertEquals(Map.of(), keychain.entries, "nothing useless is left there");
    }

    private void breakTheStore(String failure) {
        switch (failure) {
            case "refuses" -> keychain.refuse();
            case "forgets" -> keychain.givesBack = password -> null;
            default -> keychain.givesBack = password -> password.substring(1); // like the command of macOS if it is too long
        }
    }

    @Test
    void aNewPasswordReplacesTheOldOne() {
        settings.update(enter("first"));

        assertEquals(List.of(), settings.update(Map.of("api.password", "second")));

        assertEquals("second", savedPassword());
        assertEquals(List.of("second"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void aNewPasswordThatTheStoreDoesNotTakeReplacesTheOldOneAllTheSame() {
        settings.update(enter("first"));
        keychain.givesBack = password -> password.equals("first") ? password : null;

        assertEquals(List.of(), settings.update(Map.of("api.password", "second")));

        assertEquals("second", savedPassword());
        assertEquals(Map.of(), keychain.entries);
    }

    @Test
    void otherChangesKeepThePasswordWithoutAskingTheStore() {
        settings.update(enter("s3cret"));
        keychain.refuse();

        assertEquals(List.of(), settings.update(Map.of("api.password", "", "api.username", "other", "api.base-url", "https://API.example.com/v2")));
        assertEquals(List.of(), settings.setLanguage("fr"));
        keychain.work();

        assertEquals("s3cret", savedPassword());
        assertEquals("other", settings.load().get("api.username"));
    }

    @Test
    void invalidSettingsDoNotReachTheStore() {
        Map<String, String> invalid = new HashMap<>(enter("s3cret"));
        invalid.put("collection.plant-id", "none");

        assertEquals(1, settings.update(invalid).size());

        assertEquals(Map.of(), keychain.entries);
        assertFalse(Files.exists(file));
    }

    @Test
    void settingsThatCannotBeSavedLeaveNoEntryBehind() throws Exception {
        file = Files.writeString(dir.resolve("a file"), "").resolve("settings.properties");
        settings = open(Optional.of(keychain));

        assertThrows(UncheckedIOException.class, () -> settings.update(enter("s3cret")));

        assertEquals(Map.of(), keychain.entries);
    }

    // ─── One password for one server ─────────────────────────────────────────────

    @Test
    void aDifferentServerNeedsThePasswordAgain() {
        settings.update(enter("s3cret"));

        assertEquals(List.of("api.password must be entered again, because the base URL has changed"),
            settings.update(Map.of("api.base-url", "https://api.example.org/v1", "api.password", "")));

        assertEquals("s3cret", savedPassword(), "nothing has changed yet");
        assertEquals(List.of(), settings.update(Map.of("api.base-url", "https://api.example.org/v1", "api.password", "another")));
        assertEquals("another", savedPassword());
        assertEquals(List.of("another"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void theDemoIsNoWayAroundThatAndThePasswordIsForgotten() {
        settings.update(enter("s3cret"));

        assertEquals(List.of(), settings.update(Map.of("ui.mode", "demo", "api.base-url", "https://api.example.org/v1")));

        assertEquals(Map.of(), keychain.entries);
        assertEquals(List.of("api.password is required (or set SDC_API_PASSWORD)"), settings.update(Map.of("ui.mode", "api")));
    }

    @Test
    void anAddressThatIsChangedInTheFileDoesNotGetThePassword() throws Exception {
        settings.update(enter("s3cret"));
        Files.writeString(file, Files.readString(file).replace("api.example.com", "api.example.org"));

        CredentialException e = assertThrows(CredentialException.class, this::savedPassword);

        assertEquals(UNREADABLE, e.getMessage());
    }

    @Test
    void everyDataFolderHasItsOwnEntries() {
        settings.update(enter("s3cret"));
        SettingsStore other = new SettingsStore(dir.resolve("other.properties"), SettingsAndPathsTest.PARIS, Optional.of(keychain));
        other.update(enter("another"));

        other.update(Map.of("api.password", "third"));

        assertEquals("s3cret", savedPassword());
        assertEquals("third", other.password(other.load()));
    }

    // ─── Reading ─────────────────────────────────────────────────────────────────

    @Test
    void aStoreThatDoesNotGiveThePasswordSaysWhatToDo() {
        settings.update(enter("s3cret"));
        keychain.refuse();
        assertEquals(UNREADABLE, assertThrows(CredentialException.class, this::savedPassword).getMessage());

        keychain.work();
        assertEquals("s3cret", savedPassword(), "it may only have been locked");

        keychain.entries.clear();
        assertEquals(UNREADABLE, assertThrows(CredentialException.class, this::savedPassword).getMessage());
    }

    @Test
    void aPasswordThatSomebodyWritesIntoTheFileIsUsedAndMovesToTheStore() throws Exception {
        settings.update(enter("old"));
        Files.writeString(file, Files.readString(file).replace("api.password=", "api.password=new"));

        assertEquals("new", savedPassword());
        settings.movePassword();

        assertEquals("new", savedPassword());
        assertFalse(Files.readString(file).contains("new"));
        assertEquals(List.of("new"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void whereTheStoreIsMissingThePasswordHasToBeEnteredAgain() {
        settings.update(enter("s3cret"));

        settings = open(Optional.empty());

        assertEquals(List.of("api.password is required (or set SDC_API_PASSWORD)"), SettingsStore.validate(settings.load()));
        assertEquals("false", settings.forDisplay().get("api.password-set"));
        assertEquals("file", settings.forDisplay().get("api.password-place"));
    }

    @Test
    void oneStartWithoutTheStoreDoesNotLoseThePassword() {
        settings.update(enter("s3cret"));

        settings = open(Optional.empty()); // like the plain jar on Windows
        settings.setLanguage("fr");
        settings = open(Optional.of(keychain));

        assertEquals("s3cret", savedPassword());
    }

    @Test
    void aPasswordThatIsEnteredWithoutTheStoreReplacesTheOneThereLater() {
        settings.update(enter("old"));
        settings = open(Optional.empty());
        assertEquals(List.of(), settings.update(Map.of("api.password", "new")));
        assertEquals("new", savedPassword());

        settings = open(Optional.of(keychain));
        settings.movePassword();

        assertEquals("new", savedPassword());
        assertEquals(List.of("new"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void aServerThatIsChangedWithoutTheStoreNeedsThePasswordAgain() {
        settings.update(enter("s3cret"));
        settings = open(Optional.empty());
        assertEquals(List.of(), settings.update(Map.of("ui.mode", "demo", "api.base-url", "https://api.example.org/v1")));

        settings = open(Optional.of(keychain));

        assertEquals("false", settings.forDisplay().get("api.password-set"));
    }

    @Test
    void thePageGetsToKnowWhereThePasswordIsButNotThePassword() {
        assertEquals("false", settings.forDisplay().get("api.password-set"));
        assertEquals("keychain", settings.forDisplay().get("api.password-place"), "where it is going to be");

        settings.update(enter("s3cret"));

        Map<String, String> shown = settings.forDisplay();
        assertEquals("true", shown.get("api.password-set"));
        assertEquals("keychain", shown.get("api.password-place"));
        assertFalse(shown.toString().contains("s3cret"));
        assertFalse(shown.containsKey(SettingsStore.PASSWORD_ENTRY), "of no use for the page");
    }

    // ─── Moving a password that an older version saved in the file ───────────────

    @Test
    void anExistingPasswordMovesToTheStore() throws Exception {
        open(Optional.empty()).update(enter("s3cret-Ω"));

        settings.movePassword();

        assertFalse(Files.readString(file).contains("s3cret"), Files.readString(file));
        assertEquals("s3cret-Ω", savedPassword());
        assertEquals("efe", settings.load().get("api.username"), "the rest stays");
        Map<String, String> before = Map.copyOf(keychain.entries);
        settings.movePassword();
        assertEquals(before, keychain.entries, "once is enough");
    }

    @ParameterizedTest
    @ValueSource(strings = {"refuses", "forgets", "cuts off"})
    void aPasswordThatCannotBeMovedStaysUntilTheNextStart(String failure) throws Exception {
        open(Optional.empty()).update(enter("s3cret"));
        String before = Files.readString(file);
        breakTheStore(failure);

        settings.movePassword();

        assertEquals(before, Files.readString(file));
        assertEquals(Map.of(), keychain.entries);

        keychain.work();
        settings.movePassword();
        assertEquals("s3cret", savedPassword());
        assertFalse(Files.readString(file).contains("s3cret"));
    }

    @Test
    void withoutAStoreNothingMoves() throws Exception {
        settings = open(Optional.empty());
        settings.update(enter("s3cret"));
        String before = Files.readString(file);

        settings.movePassword();

        assertEquals(before, Files.readString(file));
    }

    // ─── While the system asks the user to unlock the store ──────────────────────

    @Test
    void whatElseIsSavedMeanwhileIsKept() {
        meanwhile(() -> settings.setLanguage("fr"));

        assertEquals(List.of(), settings.update(enter("s3cret")));

        assertEquals("fr", settings.load().get("ui.language"));
        assertEquals("s3cret", savedPassword());
    }

    @ParameterizedTest
    @CsvSource({"https://api.example.com/v1, new", "https://api.example.org/v1, new", "https://api.example.org/v1, old"})
    void whatIsEnteredWhileTheOldPasswordMovesWins(String address, String password) {
        open(Optional.empty()).update(enter("old"));
        meanwhile(() -> settings.update(Map.of("api.base-url", address, "api.password", password)));

        settings.movePassword();

        assertEquals(password, savedPassword());
        assertEquals(address, settings.load().get("api.base-url"));
        assertEquals(List.of(password), List.copyOf(keychain.entries.values()));
    }

    @Test
    void aPasswordThatMovesIsNotMixedUpWithTheSameOneForAnotherServer() {
        open(Optional.empty()).update(enter("s3cret"));
        keychain.beforeEachCall = () -> {
            keychain.refuse(); // the user does not unlock the store for this one, so it stays in the file
            settings.update(Map.of("api.base-url", "https://api.example.org/v1", "api.password", "s3cret"));
            keychain.work();
        };

        settings.movePassword();

        assertEquals("s3cret", savedPassword());
        assertEquals(Map.of(), keychain.entries);
    }

    @Test
    void ofTwoPasswordsThatAreSavedAtTheSameTimeOneIsLeft() {
        settings.update(enter("first"));
        meanwhile(() -> settings.update(Map.of("api.password", "second")));

        assertEquals(List.of(), settings.update(Map.of("api.password", "third")));

        assertEquals("third", savedPassword());
        assertEquals(List.of("third"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void aPasswordIsNotSavedForAServerThatItWasNotEnteredFor() {
        settings.update(enter("first"));
        meanwhile(() -> settings.update(Map.of("api.base-url", "https://api.example.org/v1", "api.password", "other")));

        assertEquals(List.of("api.password must be entered again, because the base URL has changed"),
            settings.update(Map.of("api.password", "second")));

        assertEquals("other", savedPassword());
        assertEquals(List.of("other"), List.copyOf(keychain.entries.values()));
    }

    /** Does something the next time that the store is asked. */
    private void meanwhile(Runnable something) {
        keychain.beforeEachCall = () -> {
            keychain.work();
            something.run();
        };
    }

    @Test
    @Timeout(20)
    void theSettingsCanBeReadWhileTheStoreWaitsForTheUser() throws Exception {
        FakeCredentialStore.Lock lock = keychain.lock();
        CompletableFuture<List<String>> saved = CompletableFuture.supplyAsync(() -> settings.update(enter("s3cret")));
        lock.awaitQuestion();

        String language = CompletableFuture.supplyAsync(() -> settings.load().get("ui.language")).get(5, TimeUnit.SECONDS);

        assertEquals("en", language);
        lock.unlock();
        assertEquals(List.of(), saved.get());
        assertEquals("s3cret", savedPassword());
    }

    @Test
    void changesAtTheSameTimeDoNotUndoEachOther() {
        CompletableFuture<Void> languages = CompletableFuture.runAsync(() -> IntStream.range(0, 100).mapToObj(i -> i % 2 == 0 ? "fr" : "en")
            .forEach(language -> {
                settings.setLanguage(language);
                assertEquals(language, settings.load().get("ui.language"));
            }));

        IntStream.rangeClosed(1, 100).mapToObj(String::valueOf).forEach(monitors -> {
            settings.update(Map.of("demo.monitors", monitors));
            assertEquals(monitors, settings.load().get("demo.monitors"));
        });

        languages.join();
    }

    @Test
    @Timeout(20)
    void closingTheAppMeanwhileIsNoReasonToSaveThePasswordInTheFile() throws Exception {
        settings.update(enter("old"));
        String before = Files.readString(file);
        FakeCredentialStore.Lock lock = keychain.lock();
        CompletableFuture<List<String>> saved = new CompletableFuture<>();
        Thread saving = Thread.ofVirtual().start(() -> saved.complete(settings.update(Map.of("api.password", "new"))));
        lock.awaitQuestion();

        saving.interrupt();

        assertEquals(List.of("api.password was not saved, because the app is closing"), saved.get());
        assertEquals(before, Files.readString(file));
        keychain.work();
        assertEquals("old", savedPassword());
    }

    @Test
    void onlyAFileWithAPasswordCallsItselfPrivate() throws IOException {
        settings.update(enter("s3cret"));
        assertFalse(Files.readString(file).contains("contains the API password"));

        settings = open(Optional.empty());
        settings.update(enter("s3cret"));
        assertTrue(Files.readString(file).contains("contains the API password"));
    }
}
