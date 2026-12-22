package io.github.efecaginyildirim.collector.app;

import io.github.efecaginyildirim.collector.config.AppConfig.DatabaseConfig;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.persistence.JdbcMotorDataRepository;
import io.github.efecaginyildirim.collector.persistence.RunHistory.RunRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** The commands that run until they are told to stop, each in a JVM of its own like in a terminal or a container. */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "Windows ends a process without telling it first")
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // reading the output cannot be interrupted
class LongRunningCommandsTest {

    private static final int ENDED_BY_SIGTERM = 128 + 15;

    @TempDir
    Path dir;
    private Process process;

    @AfterEach
    void endTheProcess() {
        if (process != null) {
            process.destroyForcibly();
        }
    }

    @Test
    void theDaemonCompletesTheRunInProgressBeforeItStops() throws Exception {
        String database = "jdbc:h2:file:" + dir.resolve("collector");
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1001, 1002), SyntheticFleet.Options.defaults(1, Instant.now()));
        try (FakeMonitoringServer vendor = FakeMonitoringServer.start(fleet, Clock.systemUTC(), "demo", "demo")) {
            vendor.setLatency(Duration.ofMillis(200));
            Path config = MainTest.writeConfig(dir, vendor.baseUri().toString());
            Files.writeString(config, "\ndb.url=" + database + "\nschedule.daily-time=05:30", StandardOpenOption.APPEND);

            start("daemon", "--config", config.toString(), "--run-now");
            String started = lineWith("Daemon started");
            assertTrue(started.endsWith("T05:30Z[UTC]. Stop with Ctrl+C / SIGTERM."), started);
            while (vendor.requests().isEmpty()) {
                assertTrue(process.isAlive(), this::restOfTheOutput);
                Thread.sleep(20);
            }
            stop();

            String output = restOfTheOutput();
            assertEquals(ENDED_BY_SIGTERM, process.waitFor(), output);
        }
        try (JdbcMotorDataRepository stored = JdbcMotorDataRepository.create(new DatabaseConfig(database, "sa", ""))) {
            assertEquals(List.of("SUCCESS"), stored.recentRuns(10).stream().map(RunRecord::status).toList());
        }
    }

    @Test
    void theFakeApiServesWhatTheExampleConfigurationAsksForUntilItIsStopped() throws Exception {
        start("fake-api", "--port", "0");
        String url = lineWith("Fake vendor API listening at ").replaceFirst(".* ", "");

        MainTest.Result run = MainTest.exec(Map.of("SDC_API_BASE_URL", url,
                "SDC_COLLECTION_INITIAL_START_DATE", LocalDate.now(ZoneOffset.UTC).minusDays(5).toString()),
            "run", "--config", "config/collector.example.properties", "--in-memory");
        assertEquals(0, run.exitCode(), run.output());

        stop();
        assertEquals(ENDED_BY_SIGTERM, process.waitFor());
    }

    /** Starts the app like "java -jar" does. The coverage agent comes along if this JVM has one. */
    private void start(String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream().filter(a -> a.startsWith("-javaagent:")).forEach(command::add);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName()));
        command.addAll(List.of(args));
        process = new ProcessBuilder(command).redirectErrorStream(true).start();
    }

    /** Sends SIGTERM like "docker stop"; {@code process.destroy()} would also close the output. */
    private void stop() {
        assertTrue(process.toHandle().destroy());
    }

    /** Reads what the process prints up to the line with this text. */
    private String lineWith(String text) throws IOException {
        StringBuilder before = new StringBuilder();
        String line = process.inputReader(StandardCharsets.UTF_8).readLine();
        while (line != null && !line.contains(text)) {
            before.append(line).append('\n');
            line = process.inputReader(StandardCharsets.UTF_8).readLine();
        }
        assertNotNull(line, () -> "the process ended without printing \"" + text + "\":\n" + before);
        return line;
    }

    /** @return what the process prints until it ends */
    private String restOfTheOutput() {
        BufferedReader output = process.inputReader(StandardCharsets.UTF_8);
        return output.lines().collect(Collectors.joining("\n"));
    }
}
