package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.forecast.LimitForecast;
import io.github.efecaginyildirim.collector.forecast.MonitorForecast;
import io.github.efecaginyildirim.collector.forecast.MonitorForecast.Limit;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.MonitorSummary;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import io.github.efecaginyildirim.collector.ui.CollectorService.ConnectionCheck;
import io.github.efecaginyildirim.collector.ui.CollectorService.StartResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CollectorServiceTest {

    static final Instant NOW = Instant.parse("2025-06-01T10:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path dir;
    CollectorService service;

    @AfterEach
    void close() {
        if (service != null) {
            service.close();
        }
    }

    static ProgressTracker.Progress awaitIdle(CollectorService s) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            ProgressTracker.Progress p = s.progress();
            if (!p.running() && p.lastStatus().isPresent() && !s.status().running()) {
                return p;
            }
            Thread.sleep(20);
        }
        fail("run did not finish");
        return null;
    }

    @Test
    void demoModeWorksOutOfTheBox() throws Exception {
        service = new CollectorService(dir, CLOCK);
        assertEquals(SettingsStore.Mode.DEMO, service.status().mode());
        assertTrue(service.monitors().isEmpty());

        assertEquals(StartResult.STARTED, service.startRun());
        assertEquals(StartResult.ALREADY_RUNNING, service.startRun(), "one run at a time");
        ProgressTracker.Progress p = awaitIdle(service);

        assertEquals("SUCCESS", p.lastStatus().orElseThrow(), p.lastSummary().orElse(""));
        assertEquals(6, p.monitors().size());
        assertTrue(p.monitors().stream().allMatch(m -> m.state().equals("done") && m.outcome().orElseThrow().equals("COLLECTED")));
        assertEquals(p.chunksTotal(), p.chunksDone());
        assertEquals(24, p.chunksTotal(), "6 monitors x 4 chunks for 90 days of history");

        List<MonitorSummary> monitors = service.monitors();
        assertEquals(6, monitors.size());
        assertEquals(NOW, monitors.get(0).collectedUntil().orElseThrow());
        assertEquals(1, service.runs(10).size());
        assertTrue(Files.exists(dir.resolve("data/demo.mv.db")));
    }

    @Test
    void aFileThatCannotBeWrittenCompletelyIsNotLeftTruncated() throws Exception {
        Path target = dir.resolve("motor.csv");
        Path unreadable = dir.resolve("no-such-draft"); // fails once the target is open, as a full disk does

        assertThrows(IOException.class, () -> CollectorService.copyAll(unreadable, target));

        assertFalse(Files.exists(target));
    }

    @Test
    void demoDataAndScenarioSurviveARestart() throws Exception {
        service = new CollectorService(dir, CLOCK);
        service.startRun();
        awaitIdle(service);
        String reference = service.settingsForDisplay().get("demo.reference-time");
        service.close();

        service = new CollectorService(dir, Clock.offset(CLOCK, Duration.ofDays(1)));
        assertEquals(reference, service.settingsForDisplay().get("demo.reference-time"), "same scenario after restart");
        assertEquals(6, service.monitors().size(), "data is persisted");
        service.startRun();
        ProgressTracker.Progress p = awaitIdle(service);
        assertEquals("SUCCESS", p.lastStatus().orElseThrow());
        assertEquals(NOW.plus(Duration.ofDays(1)), service.monitors().get(0).collectedUntil().orElseThrow());
        assertEquals(2, service.runs(10).size());
    }

    @Test
    void passwordIsSavedButNeverDisplayedAndModesUseSeparateDatabases() throws Exception {
        service = new CollectorService(dir, CLOCK);
        service.startRun();
        awaitIdle(service);

        List<String> problems = service.updateSettings(Map.of(
            "ui.mode", "api", "api.base-url", "http://127.0.0.1:1/api/v1", "api.username", "efe", "api.password", "pw",
            "collection.plant-id", "1", "collection.monitor-ids", "5", "collection.initial-start-date", "2025-01-01"));
        assertEquals(List.of(), problems);

        Map<String, String> shown = service.settingsForDisplay();
        assertEquals("", shown.get("api.password"));
        assertEquals("true", shown.get("api.password-set"));
        assertTrue(Files.readString(dir.resolve("settings.properties"), StandardCharsets.UTF_8).contains("api.password=pw"));
        assertTrue(service.monitors().isEmpty(), "API mode has its own database");
        assertEquals(Optional.empty(), service.progress().lastStatus(), "the run was one of the demo");

        service.updateSettings(Map.of("ui.mode", "demo"));
        assertEquals(6, service.monitors().size(), "demo data is still there");
        assertEquals(Optional.of("SUCCESS"), service.progress().lastStatus());
    }

    @Test
    void invalidSettingsOnDiskAreReportedInsteadOfRunning() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("settings.properties"), "ui.mode=api\n", StandardCharsets.UTF_8);
        service = new CollectorService(dir, CLOCK);

        assertEquals(StartResult.INVALID_SETTINGS, service.startRun());
        ProgressTracker.Progress p = service.progress();
        assertEquals("INVALID_SETTINGS", p.lastStatus().orElseThrow());
        assertTrue(p.lastSummary().orElseThrow().contains("api.base-url"), p.lastSummary().orElseThrow());
    }

    @Test
    void theChangeOfAMonitorThatHasStoppedDoesNotDependOnTheTimeRangeShown() throws Exception {
        Clock later = Clock.offset(CLOCK, Duration.ofDays(10));
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1001, 1002), SyntheticFleet.Options.defaults(1, NOW));
        try (FakeMonitoringServer api = FakeMonitoringServer.start(fleet, later, "demo", "demo")) {
            service = new CollectorService(dir, CLOCK);
            assertEquals(List.of(), service.updateSettings(Map.of(
                "ui.mode", "api", "api.base-url", api.baseUri().toString(), "api.username", "demo", "api.password", "demo",
                "collection.plant-id", "1", "collection.monitor-ids", "1001,1002", "collection.initial-start-date", "2025-03-01")));
            service.startRun();
            awaitIdle(service);
            service.close();

            api.inject(r -> r.monitorId().orElse(0) == 1002, FakeMonitoringServer.Fault.status(404), -1);
            service = new CollectorService(dir, later);
            service.startRun();
            assertEquals("PARTIAL", awaitIdle(service).lastStatus().orElseThrow());

            List<Optional<Double>> changes = Stream.of(30, 90).map(days -> service.strips(List.of(1002), ComputedFeature.VRMSX,
                later.instant().minus(Duration.ofDays(days)), 400).get(0).change()).toList();
            assertTrue(changes.get(1).isPresent());
            assertEquals(changes.get(1), changes.get(0));
        }
    }

    @Test
    void aMonitorThatIsWearingOutHasAForecast() throws Exception {
        service = new CollectorService(dir, CLOCK);
        assertEquals(List.of(), service.forecasts(), "nothing has been collected yet");
        service.startRun();
        awaitIdle(service);

        assertEquals(List.of(new MonitorForecast(1004, ComputedFeature.VRMSX, Limit.WARNING, new LimitForecast(3, 7))), service.forecasts());
    }

    @Test
    void aForecastLastsForAWeekWithoutNewData() throws Exception {
        service = new CollectorService(dir, CLOCK);
        service.startRun();
        awaitIdle(service);
        service.close();

        service = new CollectorService(dir, Clock.offset(CLOCK, Duration.ofDays(6)));
        assertEquals(1, service.forecasts().size());
        service.close();

        service = new CollectorService(dir, Clock.offset(CLOCK, Duration.ofDays(7)));
        assertEquals(List.of(), service.forecasts(), "the last sample was from four hours before the collection");
    }

    @Test
    void theForecastDoesNotUseWhatIsLeftOutByHand() throws Exception {
        service = new CollectorService(dir, CLOCK);
        service.startRun();
        awaitIdle(service);
        List<MonitorForecast> all = service.forecasts();
        assertEquals(1, all.size());

        service.addExclusion(1001, lastDays(35, 0), "another monitor");
        service.addExclusion(1004, lastDays(12, 9), "three days of a week");
        assertEquals(List.of(1004), service.forecasts().stream().map(MonitorForecast::monitorId).toList());

        long repair = service.addExclusion(1004, lastDays(35, 14), "before the repair").id();
        assertEquals(List.of(), service.forecasts(), "two weeks are not enough");

        service.removeExclusion(repair);
        assertEquals(1, service.forecasts().size());
        service.addExclusion(1004, lastDays(8, 0), "sensor fault");
        assertEquals(List.of(), service.forecasts(), "the newest value that is left is too old");
    }

    private static TimeWindow lastDays(int from, int to) {
        return new TimeWindow(NOW.minus(Duration.ofDays(from)), NOW.minus(Duration.ofDays(to)).plusSeconds(1));
    }

    @Test
    void connectionCheckReportsSuccessAndFailure() throws Exception {
        service = new CollectorService(dir, CLOCK);
        ConnectionCheck demo = service.testConnection(Map.of());
        assertTrue(demo.ok(), demo.message());
        assertEquals(6, demo.found().size());

        int closedPort;
        try (ServerSocket s = new ServerSocket(0)) {
            closedPort = s.getLocalPort();
        }
        ConnectionCheck unreachable = service.testConnection(Map.of("ui.mode", "api",
            "api.base-url", "http://127.0.0.1:" + closedPort + "/api/v1", "api.username", "u", "api.password", "p",
            "collection.plant-id", "1", "collection.monitor-ids", "5", "collection.initial-start-date", "2025-01-01"));
        assertFalse(unreachable.ok());
        assertTrue(unreachable.message().contains("/login"), unreachable.message());
        assertEquals(SettingsStore.Mode.DEMO, service.status().mode(), "testing does not save anything");

        ConnectionCheck incomplete = service.testConnection(Map.of("ui.mode", "api"));
        assertFalse(incomplete.ok());
        assertTrue(incomplete.problems().getFirst().startsWith("api.base-url is required"), incomplete.toString());
        assertEquals(List.of("demo.monitors must be an integer"), service.testConnection(Map.of("demo.monitors", "")).problems());
    }

    @Test
    void theConnectionTestDoesNotSendTheSavedPasswordToADifferentServer() throws Exception {
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1001), SyntheticFleet.Options.defaults(1, NOW));
        try (FakeMonitoringServer first = FakeMonitoringServer.start(fleet, CLOCK, "u", "pw");
             FakeMonitoringServer other = FakeMonitoringServer.start(fleet, CLOCK, "u", "pw")) {
            service = new CollectorService(dir, CLOCK);
            assertEquals(List.of(), service.updateSettings(Map.of("ui.mode", "api", "api.base-url", first.baseUri().toString(), "api.username", "u",
                "api.password", "pw", "collection.plant-id", "1", "collection.monitor-ids", "1001", "collection.initial-start-date", "2025-05-01")));
            assertTrue(service.testConnection(Map.of("api.password", "")).ok());

            ConnectionCheck check = service.testConnection(Map.of("api.base-url", other.baseUri().toString(), "api.password", ""));

            assertEquals(List.of("api.password must be entered again, because the base URL has changed"), check.problems());
            assertEquals(List.of(), other.requests());
            assertTrue(service.testConnection(Map.of("api.base-url", other.baseUri().toString(), "api.password", "pw")).ok());
        }
    }

    @Test
    void scheduleIsAppliedWhenEnabled() {
        service = new CollectorService(dir, Clock.systemUTC());
        assertTrue(service.status().nextRun().isEmpty());

        assertEquals(List.of(), service.updateSettings(Map.of("schedule.enabled", "true", "schedule.daily-time", "06:30",
            "schedule.zone", "Europe/Istanbul")));
        var next = service.status().nextRun().orElseThrow();
        assertEquals("06:30", next.toLocalTime().toString());
        assertEquals("Europe/Istanbul", next.getZone().getId());

        service.updateSettings(Map.of("schedule.enabled", "false"));
        assertTrue(service.status().nextRun().isEmpty());
    }

    @Test
    @Timeout(20)
    void savingSettingsJustWhenTheScheduleFiresIsQuick() throws Exception {
        Duration elapsed = whileTheScheduleFires(() -> service.updateSettings(Map.of("schedule.enabled", "false")));

        assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "saving took " + elapsed);
        assertTrue(service.status().nextRun().isEmpty());
    }

    @Test
    @Timeout(20)
    void closingJustWhenTheScheduleFiresIsQuickAndStartsNothing() throws Exception {
        Duration elapsed = whileTheScheduleFires(() -> service.close());

        assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "closing took " + elapsed);
        assertFalse(service.status().running());
        service = new CollectorService(dir, CLOCK);
        assertEquals(List.of(), service.runs(1));
    }

    /**
     * Runs something that ends the schedule while its thread wants to start a collection but does not get the lock.
     *
     * @return how long that took; the thread has ended by then
     */
    private Duration whileTheScheduleFires(Runnable action) throws InterruptedException {
        Clock almostNine = Clock.fixed(Instant.parse("2025-06-01T08:59:59.900Z"), ZoneOffset.UTC); // it is 09:00 every 100 ms
        service = new CollectorService(dir, almostNine);
        Duration elapsed;
        synchronized (service.lock) {
            assertEquals(List.of(), service.updateSettings(Map.of("schedule.enabled", "true", "schedule.daily-time", "09:00",
                "schedule.zone", "UTC")));
            while (schedulerThreads().noneMatch(t -> t.getState() == Thread.State.BLOCKED)) {
                Thread.sleep(5);
            }
            long start = System.nanoTime();
            action.run();
            elapsed = Duration.ofNanos(System.nanoTime() - start);
        }
        while (schedulerThreads().findAny().isPresent()) {
            Thread.sleep(5);
        }
        return elapsed;
    }

    private static Stream<Thread> schedulerThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals("daily-scheduler"));
    }

    @Test
    @Timeout(20)
    void closingDuringACollectionIsQuickAndLeavesAReadableDatabase() throws Exception {
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1001, 1002), SyntheticFleet.Options.defaults(1, NOW));
        try (FakeMonitoringServer api = FakeMonitoringServer.start(fleet, CLOCK, "demo", "demo")) {
            api.inject(r -> r.monitorId().orElse(0) == 1002, FakeMonitoringServer.Fault.delay(Duration.ofSeconds(60)), -1);
            service = new CollectorService(dir, CLOCK);
            assertEquals(List.of(), service.updateSettings(Map.of(
                "ui.mode", "api", "api.base-url", api.baseUri().toString(), "api.username", "demo", "api.password", "demo",
                "collection.plant-id", "1", "collection.monitor-ids", "1001,1002", "collection.initial-start-date", "2025-05-01")));
            service.startRun();
            while (service.progress().monitors().stream().noneMatch(m -> m.state().equals("done"))) {
                Thread.sleep(10);
            }

            long start = System.nanoTime();
            service.close();
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

            assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "a slow request must not hold up closing: " + elapsed);
            service = new CollectorService(dir, CLOCK);
            assertEquals("PARTIAL", service.runs(10).get(0).status(), "the stopped run is in the history");
            assertEquals(List.of(1001), service.monitors().stream().filter(m -> m.computedSamples() > 0)
                .map(MonitorSummary::monitorId).toList(), "what was saved is still there");
        }
    }
}
