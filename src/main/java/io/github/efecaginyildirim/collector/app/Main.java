package io.github.efecaginyildirim.collector.app;

import io.github.efecaginyildirim.collector.api.HttpMonitoringApi;
import io.github.efecaginyildirim.collector.api.MonitoringApi;
import io.github.efecaginyildirim.collector.api.RetryPolicy;
import io.github.efecaginyildirim.collector.collect.CollectionJob;
import io.github.efecaginyildirim.collector.collect.DailyScheduler;
import io.github.efecaginyildirim.collector.collect.RunHistoryListener;
import io.github.efecaginyildirim.collector.collect.RunReport;
import io.github.efecaginyildirim.collector.collect.SnapshotWriter;
import io.github.efecaginyildirim.collector.config.AppConfig.CollectionConfig;
import io.github.efecaginyildirim.collector.config.AppConfig;
import io.github.efecaginyildirim.collector.config.ConfigException;
import io.github.efecaginyildirim.collector.config.ConfigLoader;
import io.github.efecaginyildirim.collector.credential.CredentialStore;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.persistence.DatasetQuery;
import io.github.efecaginyildirim.collector.persistence.DatasetRow;
import io.github.efecaginyildirim.collector.persistence.H2Database;
import io.github.efecaginyildirim.collector.persistence.JdbcMotorDataRepository;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.MonitorSummary;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader;
import io.github.efecaginyildirim.collector.persistence.MotorDataRepository;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import io.github.efecaginyildirim.collector.ui.AppPaths;
import io.github.efecaginyildirim.collector.ui.Browser;
import io.github.efecaginyildirim.collector.update.Edition;
import io.github.efecaginyildirim.collector.window.WindowToolkit;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Level;
import java.util.stream.IntStream;

/**
 * Command-line entry point.
 *
 * <pre>
 *   run        collect once and exit (for cron / Windows Task Scheduler)   exit 0 / 2 partial / 1 failed
 *   daemon     stay running and collect every day at schedule.daily-time
 *   demo       full backfill + incremental run against the built-in fake API, no setup needed
 *   benchmark  compare request concurrency levels against the fake API with artificial latency
 *   fake-api   serve the fake vendor API on a port, e.g. for trying "run" by hand
 *   ui         the desktop app: a local web UI in the app's own window, or in the browser when run from the jar
 * </pre>
 */
public final class Main {

    static final int EXIT_USAGE = 64;
    static final int EXIT_CONFIG = 78;
    static final String DEFAULT_CONFIG = "config/collector.properties";

    private Main() { }

    /**
     * @param args command and options
     */
    public static void main(String[] args) {
        System.exit(execute(args, System.out, System.getenv()));
    }

    /**
     * Runs a command; separated from {@link #main} so it can be tested without exiting the JVM.
     *
     * @param args command and options
     * @param out  where human-readable output goes
     * @param env  environment variables (for {@code SDC_*} overrides)
     * @return process exit code
     */
    static int execute(String[] args, PrintStream out, Map<String, String> env) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            out.println("error: " + e.getMessage());
            usage(out);
            return EXIT_USAGE;
        }
        try {
            return switch (options.command()) {
                case "run" -> run(options, out, env);
                case "daemon" -> daemon(options, out, env);
                case "demo" -> demo(options, out);
                case "benchmark" -> benchmark(options, out);
                case "fake-api" -> fakeApi(options, out);
                case "ui" -> ui(options, out, env);
                default -> { // help
                    usage(out);
                    yield 0;
                }
            };
        } catch (ConfigException e) {
            out.println(e.getMessage());
            return EXIT_CONFIG;
        } catch (IllegalArgumentException e) {
            out.println("error: " + e.getMessage());
            return EXIT_USAGE;
        } catch (RuntimeException e) {
            out.println("error: " + e);
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 1;
        } catch (IOException e) {
            out.println("error: " + e.getMessage());
            return 1;
        }
    }

    // ─── Commands ────────────────────────────────────────────────────────────────

    private static int run(Options o, PrintStream out, Map<String, String> env) {
        AppConfig config = loadConfig(o, env);
        Logging.configure(o.flag("verbose") ? Level.INFO : Level.WARNING, config.output().logDirectory());
        try (JdbcMotorDataRepository repo = repository(config, o)) {
            RunReport report = productionJob(config, repo).run(new RunHistoryListener(repo));
            out.print(report.summary());
            return report.status().exitCode();
        }
    }

    private static int daemon(Options o, PrintStream out, Map<String, String> env) throws InterruptedException {
        AppConfig config = loadConfig(o, env);
        Logging.configure(Level.INFO, config.output().logDirectory());
        JdbcMotorDataRepository repo = repository(config, o);
        CollectionJob job = productionJob(config, repo);
        RunHistoryListener history = new RunHistoryListener(repo);
        DailyScheduler scheduler = new DailyScheduler(config.schedule().dailyRunTime(), config.schedule().zone(),
            Clock.systemUTC(), () -> out.print(job.run(history).summary()));
        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            scheduler.close();
            repo.close();
            stopped.countDown();
        }, "shutdown"));
        scheduler.start();
        if (o.flag("run-now")) {
            scheduler.runNow();
        }
        out.println("Daemon started; next scheduled run at " + scheduler.nextRunTime().orElseThrow() + ". Stop with Ctrl+C / SIGTERM.");
        stopped.await();
        return 0;
    }

    private static int demo(Options o, PrintStream out) throws IOException {
        int days = o.intOption("days", 60, 1);
        int monitorCount = o.intOption("monitors", 6);
        long seed = o.intOption("seed", 42);
        Logging.configure(o.flag("verbose") ? Level.INFO : Level.SEVERE, Optional.empty());

        Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        ShiftableClock clock = new ShiftableClock(start);
        List<Integer> ids = monitorIds(monitorCount);
        SyntheticFleet fleet = SyntheticFleet.create(1, ids, SyntheticFleet.Options.defaults(seed, start));

        try (FakeMonitoringServer server = FakeMonitoringServer.start(fleet, clock, "demo", "demo");
             JdbcMotorDataRepository repo = H2Database.inMemory()) {
            CollectionConfig cc = new CollectionConfig(1, ids,
                LocalDate.ofInstant(start.minus(Duration.ofDays(days)), ZoneOffset.UTC),
                Duration.ofDays(3), Duration.ofDays(30), Duration.ofMinutes(5));
            CollectionJob job = new CollectionJob(demoApi(server), repo, cc, 8, clock,
                o.value("snapshot-dir").map(Path::of).map(SnapshotWriter::new));

            out.println("Fake vendor API at " + server.baseUri() + " serving " + monitorCount + " synthetic monitors.");
            out.println();
            out.println("== Run 1: initial backfill of " + days + " days ==");
            out.print(job.run(new RunHistoryListener(repo)).summary());
            long backfillRequests = server.requests().size();

            clock.advance(Duration.ofDays(1));
            server.resetRecording();
            out.println();
            out.println("== Run 2: one day later - only watermark minus 3 days overlap is fetched ==");
            RunReport second = job.run(new RunHistoryListener(repo));
            out.print(second.summary());
            out.printf(Locale.ROOT, "HTTP requests: %d for the backfill, %d for the incremental run%n%n", backfillRequests, server.requests().size());

            out.print(healthTable(repo, ids));
            out.printf(Locale.ROOT, "Run history: %d runs stored%n", repo.recentRuns(10).size());
            return second.status().exitCode();
        }
    }

    private static int benchmark(Options o, PrintStream out) throws IOException {
        int monitorCount = o.intOption("monitors", 10);
        int days = o.intOption("days", 180, 1);
        int latencyMs = o.intOption("latency-ms", 50, 0);
        List<Integer> levels = o.value("concurrency").map(Main::concurrencyLevels).orElse(List.of(1, 2, 4, 8, 16));
        Logging.configure(Level.SEVERE, Optional.empty());

        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        List<Integer> ids = monitorIds(monitorCount);
        SyntheticFleet fleet = SyntheticFleet.create(1, ids, SyntheticFleet.Options.defaults(7, now));
        out.printf(Locale.ROOT, "Benchmark: %d monitors, %d days of history, %d ms latency per request%n", monitorCount, days, latencyMs);
        out.printf(Locale.ROOT, "%-12s %-10s %-10s %-9s %s%n", "concurrency", "elapsed", "requests", "speedup", "max in flight");

        try (FakeMonitoringServer server = FakeMonitoringServer.start(fleet, Clock.fixed(now, ZoneOffset.UTC), "demo", "demo")) {
            server.setLatency(Duration.ofMillis(latencyMs));
            CollectionConfig cc = new CollectionConfig(1, ids, LocalDate.ofInstant(now.minus(Duration.ofDays(days)), ZoneOffset.UTC),
                Duration.ofDays(3), Duration.ofDays(30), Duration.ofMinutes(10));
            double baseline = 0;
            for (int level : levels) {
                server.resetRecording();
                double seconds;
                RunReport report;
                try (JdbcMotorDataRepository repo = H2Database.inMemory()) {
                    CollectionJob job = new CollectionJob(demoApi(server), repo, cc, level,
                        Clock.fixed(now, ZoneOffset.UTC), Optional.empty());
                    long t0 = System.nanoTime();
                    report = job.run();
                    seconds = (System.nanoTime() - t0) / 1e9;
                }
                if (report.status() != RunReport.Status.SUCCESS) {
                    out.print(report.summary());
                    return 1;
                }
                baseline = baseline == 0 ? seconds : baseline;
                out.printf(Locale.ROOT, "%-12d %-10s %-10d %-9s %d%n", level, String.format(Locale.ROOT, "%.2f s", seconds),
                    server.requests().size(), String.format(Locale.ROOT, "%.1fx", baseline / seconds), server.maxConcurrentRequests());
            }
        }
        return 0;
    }

    private static int fakeApi(Options o, PrintStream out) throws IOException, InterruptedException {
        int port = o.intOption("port", 8080);
        List<Integer> ids = monitorIds(o.intOption("monitors", 6));
        Instant now = Instant.now();
        SyntheticFleet fleet = SyntheticFleet.create(1, ids, SyntheticFleet.Options.defaults(o.intOption("seed", 42), now));
        Logging.configure(Level.INFO, Optional.empty());
        CountDownLatch stopped = new CountDownLatch(1);
        FakeMonitoringServer server = FakeMonitoringServer.start(fleet, Clock.systemUTC(), "demo", "demo",
            o.value("host").orElse("127.0.0.1"), port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            stopped.countDown();
        }, "shutdown"));
        out.println("Fake vendor API listening at " + server.baseUri());
        out.println("  username/password: demo / demo, plant id: 1, monitor ids: " + ids);
        out.println("  try: java -jar sensor-data-collector.jar run --config config/collector.example.properties --in-memory");
        stopped.await();
        return 0;
    }

    private static int ui(Options o, PrintStream out, Map<String, String> env) throws IOException, InterruptedException {
        Path dataDirectory = dataDirectory(o, env);
        Level consoleLevel = o.flag("verbose") ? Level.INFO : Level.WARNING;
        try {
            Logging.configure(consoleLevel, Optional.of(dataDirectory.resolve("logs")));
        } catch (UncheckedIOException e) { // if the data folder itself is the problem, the app explains that in its window
            Logging.configure(consoleLevel, Optional.empty());
            out.println("warning: " + e.getMessage());
        }
        boolean headless = o.flag("no-browser");
        DesktopApp app = new DesktopApp(dataDirectory, o.intOption("port", 0), out,
            new DesktopApp.Surroundings(CredentialStore.find(), headless ? link -> false : Browser::open, Edition.current()),
            headless ? WindowToolkit.NONE : WindowToolkit.find());
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop, "shutdown"));
        return app.run();
    }

    /** The desktop app's data folder: {@code --data-dir}, else {@code SDC_DATA_DIR}, else the platform's app-data folder. */
    static Path dataDirectory(Options o, Map<String, String> env) {
        return o.value("data-dir")
            .or(() -> Optional.ofNullable(env.get("SDC_DATA_DIR")).filter(v -> !v.isBlank()))
            .map(Path::of)
            .orElseGet(AppPaths::defaultDataDirectory);
    }

    // ─── Wiring ──────────────────────────────────────────────────────────────────

    private static AppConfig loadConfig(Options o, Map<String, String> env) {
        return ConfigLoader.load(Path.of(o.value("config").orElse(DEFAULT_CONFIG)), env);
    }

    private static JdbcMotorDataRepository repository(AppConfig config, Options o) {
        if (o.flag("in-memory")) {
            return H2Database.inMemory();
        }
        JdbcMotorDataRepository repo = JdbcMotorDataRepository.create(config.database().orElseThrow(() -> new ConfigException(List.of(
            "db.url is required for this command (or pass --in-memory to try without a database)"))));
        repo.initialize();
        return repo;
    }

    private static CollectionJob productionJob(AppConfig config, MotorDataRepository repo) {
        return new CollectionJob(HttpMonitoringApi.create(config.api()), repo, config.collection(),
            config.api().maxConcurrentRequests(), Clock.systemUTC(),
            config.output().snapshotDirectory().map(SnapshotWriter::new));
    }

    private static MonitoringApi demoApi(FakeMonitoringServer server) {
        return new HttpMonitoringApi(server.baseUri(), "demo", () -> "demo", HttpClient.newHttpClient(), Duration.ofSeconds(30),
            RetryPolicy.defaults(3), Thread::sleep, RetryPolicy.jitter());
    }

    private static List<Integer> monitorIds(int count) {
        if (count < 1 || count > 1000) {
            throw new IllegalArgumentException("--monitors must be between 1 and 1000");
        }
        return IntStream.rangeClosed(1001, 1000 + count).boxed().toList();
    }

    private static List<Integer> concurrencyLevels(String csv) {
        String levels = csv.replace(" ", "");
        if (!levels.matches("[1-9]\\d{0,3}(,[1-9]\\d{0,3})*")) {
            throw new IllegalArgumentException("--concurrency must be a list like 1,4,8, got '" + csv + "'");
        }
        return Arrays.stream(levels.split(",")).map(Integer::valueOf).toList();
    }

    /** Compares the first and last week of key bearing indicators per monitor. */
    static String healthTable(MotorDataReader reader, List<Integer> ids) {
        StringBuilder sb = new StringBuilder("Fleet health (first week -> last week of collected data)\n");
        sb.append(String.format(Locale.ROOT, "  %-6s %-24s %-7s %-22s %s%n", "id", "monitor", "health", "kurtosis X", "BPFO amplitude"));
        for (MonitorSummary m : reader.monitors()) {
            if (!ids.contains(m.monitorId()) || m.collectedUntil().isEmpty() || m.computedSamples() == 0) {
                continue;
            }
            Instant end = m.collectedUntil().get();
            List<DatasetRow> rows = new ArrayList<>();
            reader.query(new DatasetQuery(List.of(m.monitorId()), new TimeWindow(Instant.EPOCH, end),
                List.of(ComputedFeature.KURTACCLX, ComputedFeature.BPFO)), rows::add);
            Instant first = rows.get(0).time();
            Instant last = rows.get(rows.size() - 1).time();
            Integer health = m.latestStatus().map(s -> s.status().healthScore()).orElse(null);
            sb.append(String.format(Locale.ROOT, "  %-6d %-24s %-7s %-22s %s%n", m.monitorId(), m.machineName() + " " + m.monitorName(),
                health == null ? "-" : health, trend(rows, 0, first, last), trend(rows, 1, first, last)));
        }
        return sb.toString();
    }

    private static String trend(List<DatasetRow> rows, int column, Instant first, Instant last) {
        double early = mean(rows, column, first, first.plus(Duration.ofDays(7)));
        double late = mean(rows, column, last.minus(Duration.ofDays(7)), last.plusSeconds(1));
        String arrow = late > early * 1.25 ? "  RISING" : late < early * 0.8 ? "  FALLING" : "";
        return String.format(Locale.ROOT, "%.2f -> %.2f%s", early, late, arrow);
    }

    private static double mean(List<DatasetRow> rows, int column, Instant from, Instant to) {
        return rows.stream()
            .filter(r -> !r.time().isBefore(from) && r.time().isBefore(to))
            .map(r -> r.value(column))
            .filter(v -> v.isPresent())
            .mapToDouble(v -> v.getAsDouble())
            .average().orElse(Double.NaN);
    }

    private static void usage(PrintStream out) {
        out.println("""
            Usage: java -jar sensor-data-collector.jar <command> [options]

            Commands:
              run        Collect once and exit. Exit code 0 = success, 2 = partial, 1 = failed.
              daemon     Keep running and collect daily at schedule.daily-time (schedule.zone).
              demo       Backfill + incremental run against a built-in fake API. No setup needed.
              benchmark  Compare request concurrency levels against the fake API.
              fake-api   Serve the fake vendor API (default port 8080).
              ui         Open the desktop app (local web UI, demo mode by default). It has its own window when
                         installed as an app; this jar opens it in the browser.
              help       Show this text.

            Options:
              --config <file>        configuration file (default: config/collector.properties)
              --in-memory            run/daemon: keep data in memory instead of SQL Server
              --run-now              daemon: also run immediately at start
              --verbose              more log output
              --days <n>             demo/benchmark: days of history (60 / 180)
              --monitors <n>         demo/benchmark/fake-api: number of synthetic monitors, two per motor (6 / 10 / 6)
              --seed <n>             demo/fake-api: random seed of the synthetic data
              --snapshot-dir <dir>   demo: also write JSON snapshots
              --latency-ms <n>       benchmark: artificial latency per request (50)
              --concurrency <list>   benchmark: levels to compare (1,2,4,8,16)
              --port <n>             fake-api/ui: TCP port (8080 / any free one)
              --host <address>       fake-api: interface to bind (127.0.0.1; use 0.0.0.0 in containers)
              --data-dir <dir>       ui: settings and data folder (default: SDC_DATA_DIR, else the platform's app-data folder)
              --no-browser           ui: print the link instead of opening the browser

            Every configuration key can be overridden by an environment variable,
            e.g. api.password -> SDC_API_PASSWORD.""");
    }

    /** Minimal option parser: one command followed by {@code --name value} and {@code --flag} options. */
    record Options(String command, Map<String, String> values) {

        private static final List<String> FLAGS = List.of("in-memory", "run-now", "verbose", "no-browser");

        /** The commands and their options; all of them also accept {@code --verbose}. */
        static final Map<String, List<String>> COMMANDS = Map.of(
            "run", List.of("config", "in-memory"),
            "daemon", List.of("config", "in-memory", "run-now"),
            "demo", List.of("days", "monitors", "seed", "snapshot-dir"),
            "benchmark", List.of("days", "monitors", "latency-ms", "concurrency"),
            "fake-api", List.of("host", "port", "monitors", "seed"),
            "ui", List.of("data-dir", "port", "no-browser"),
            "help", List.of());

        static Options parse(String[] args) {
            if (args.length == 0 || List.of(args).contains("--help") || List.of(args).contains("-h")) {
                return new Options("help", Map.of());
            }
            String command = args[0];
            List<String> known = COMMANDS.get(command);
            if (known == null) {
                throw new IllegalArgumentException("unknown command '" + command + "'");
            }
            Map<String, String> values = new HashMap<>();
            for (int i = 1; i < args.length; i++) {
                if (!args[i].startsWith("--")) {
                    throw new IllegalArgumentException("unexpected argument '" + args[i] + "'");
                }
                String name = args[i].substring(2);
                if (!known.contains(name) && !name.equals("verbose")) {
                    throw new IllegalArgumentException("unknown option --" + name + " for " + command);
                }
                if (FLAGS.contains(name)) {
                    values.put(name, "true");
                } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    values.put(name, args[++i]);
                } else {
                    throw new IllegalArgumentException("option --" + name + " needs a value");
                }
            }
            return new Options(command, values);
        }

        Optional<String> value(String name) {
            return Optional.ofNullable(values.get(name));
        }

        boolean flag(String name) {
            return values.containsKey(name);
        }

        int intOption(String name, int defaultValue) {
            String v = values.get(name);
            if (v == null) {
                return defaultValue;
            }
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + name + " must be an integer, got '" + v + "'");
            }
        }

        int intOption(String name, int defaultValue, int min) {
            int value = intOption(name, defaultValue);
            if (value < min) {
                throw new IllegalArgumentException("--" + name + " must be at least " + min + ", got " + value);
            }
            return value;
        }
    }
}
