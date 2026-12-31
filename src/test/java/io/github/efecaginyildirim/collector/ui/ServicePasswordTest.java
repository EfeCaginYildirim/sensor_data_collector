package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.credential.FakeCredentialStore;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.ui.CollectorService.ConnectionCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.github.efecaginyildirim.collector.ui.SettingsPasswordTest.UNREADABLE;
import static org.junit.jupiter.api.Assertions.*;

/** What the service does with a password that is in the credential store of the system. */
@Timeout(30)
class ServicePasswordTest {

    @TempDir
    Path dir;
    final FakeCredentialStore keychain = new FakeCredentialStore();
    FakeMonitoringServer api;
    CollectorService service;

    @BeforeEach
    void start() throws Exception {
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1001), SyntheticFleet.Options.defaults(1, CollectorServiceTest.NOW));
        api = FakeMonitoringServer.start(fleet, CollectorServiceTest.CLOCK, "efe", "s3cret");
        service = new CollectorService(dir, CollectorServiceTest.CLOCK, Optional.of(keychain));
    }

    @AfterEach
    void close() {
        service.close();
        api.close();
    }

    private void useTheApi() {
        assertEquals(List.of(), service.updateSettings(Map.of("ui.mode", "api", "api.base-url", api.baseUri().toString(),
            "api.username", "efe", "api.password", "s3cret", "collection.plant-id", "1", "collection.monitor-ids", "1001",
            "collection.initial-start-date", "2025-05-01")));
    }

    private String settingsFile() throws IOException {
        return Files.readString(dir.resolve("settings.properties"));
    }

    @Test
    void theConnectionTestAndTheCollectionGetItFromThere() throws Exception {
        useTheApi();
        assertFalse(settingsFile().contains("s3cret"));

        assertTrue(service.testConnection(Map.of("api.password", "")).ok());
        service.startRun();

        assertEquals(Optional.of("SUCCESS"), CollectorServiceTest.awaitIdle(service).lastStatus());
    }

    @Test
    void ifTheStoreDoesNotGiveItTheMessageSaysWhatToDo() throws Exception {
        useTheApi();
        keychain.refuse();

        assertEquals(new ConnectionCheck(false, UNREADABLE, List.of(), List.of(), List.of()), service.testConnection(Map.of()));
        service.startRun();
        ProgressTracker.Progress progress = CollectorServiceTest.awaitIdle(service);

        assertEquals(Optional.of("FAILED"), progress.lastStatus());
        assertTrue(progress.lastSummary().orElseThrow().contains("fetching plant 1 failed: " + UNREADABLE), progress.lastSummary().orElseThrow());
        assertEquals(List.of(), api.requests(), "nobody gets something else instead of the password");
    }

    @Test
    void theAppGoesOnWhileTheSystemAsksTheUserToUnlockTheStore() throws Exception {
        useTheApi();
        FakeCredentialStore.Lock lock = keychain.lock();
        service.startRun();
        lock.awaitQuestion();

        CompletableFuture<Boolean> running = CompletableFuture.supplyAsync(() -> service.progress().running() && service.status().running());

        assertTrue(running.get(5, TimeUnit.SECONDS), "the page asks for both every second");
        lock.unlock();
        assertEquals(Optional.of("SUCCESS"), CollectorServiceTest.awaitIdle(service).lastStatus());
    }

    @Test
    void closingEndsACollectionThatWaitsForThePassword() throws Exception {
        useTheApi();
        FakeCredentialStore.Lock lock = keychain.lock();
        service.startRun();
        lock.awaitQuestion();

        assertClosesQuickly();

        keychain.work();
        service = new CollectorService(dir, CollectorServiceTest.CLOCK, Optional.of(keychain));
        assertEquals("FAILED", service.runs(1).get(0).status());
    }

    // ─── The first start after an update from a version that saved it in the file ─

    private void updateFromAnOlderVersion() throws IOException {
        service.close();
        service = new CollectorService(dir, CollectorServiceTest.CLOCK);
        useTheApi();
        service.close();
        assertTrue(settingsFile().contains("s3cret"));
        service = new CollectorService(dir, CollectorServiceTest.CLOCK, Optional.of(keychain));
    }

    @Test
    void anExistingPasswordMovesToTheStoreInTheBackground() throws Exception {
        FakeCredentialStore.Lock lock = keychain.lock();
        updateFromAnOlderVersion();
        lock.awaitQuestion();
        service.startRun();
        assertEquals(Optional.of("SUCCESS"), CollectorServiceTest.awaitIdle(service).lastStatus(), "with the one in the file");

        lock.unlock();
        while (service.settingsForDisplay().get("api.password-place").equals("file")) {
            Thread.sleep(5);
        }

        assertFalse(settingsFile().contains("s3cret"));
        assertTrue(service.testConnection(Map.of()).ok());
        assertEquals(List.of("s3cret"), List.copyOf(keychain.entries.values()));
    }

    @Test
    void closingDoesNotWaitForAPasswordThatCannotMoveYet() throws Exception {
        FakeCredentialStore.Lock lock = keychain.lock();
        updateFromAnOlderVersion();
        lock.awaitQuestion();

        assertClosesQuickly();

        lock.awaitGivingUp();
        assertTrue(settingsFile().contains("s3cret"), "it is not lost");
        assertEquals(Map.of(), keychain.entries);
    }

    private void assertClosesQuickly() {
        long start = System.nanoTime();
        service.close();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "closing took " + elapsed);
    }
}
