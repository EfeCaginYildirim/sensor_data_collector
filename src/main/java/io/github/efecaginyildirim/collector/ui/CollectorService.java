package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.api.ApiException;
import io.github.efecaginyildirim.collector.api.HttpMonitoringApi;
import io.github.efecaginyildirim.collector.api.MonitoringApi;
import io.github.efecaginyildirim.collector.api.RetryPolicy;
import io.github.efecaginyildirim.collector.collect.DailyScheduler;
import io.github.efecaginyildirim.collector.collect.CollectionJob;
import io.github.efecaginyildirim.collector.collect.RunHistoryListener;
import io.github.efecaginyildirim.collector.collect.RunListener;
import io.github.efecaginyildirim.collector.config.AppConfig;
import io.github.efecaginyildirim.collector.config.AppConfig.CollectionConfig;
import io.github.efecaginyildirim.collector.config.ConfigException;
import io.github.efecaginyildirim.collector.dataset.CsvWriter;
import io.github.efecaginyildirim.collector.dataset.DatasetPipeline;
import io.github.efecaginyildirim.collector.dataset.DatasetSpec;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.model.Plant;
import io.github.efecaginyildirim.collector.persistence.DatasetQuery;
import io.github.efecaginyildirim.collector.persistence.DatasetRow;
import io.github.efecaginyildirim.collector.persistence.H2Database;
import io.github.efecaginyildirim.collector.persistence.JdbcMotorDataRepository;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.MonitorSummary;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.StatusSnapshot;
import io.github.efecaginyildirim.collector.persistence.RunHistory.RunRecord;
import io.github.efecaginyildirim.collector.persistence.SampleExclusion;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import io.github.efecaginyildirim.collector.ui.SettingsStore.Mode;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/**
 * Everything the desktop UI does, behind one thread-safe facade: settings, collection runs,
 * progress, schedule and read access to the collected data.
 *
 * <ul>
 *   <li><b>Storage.</b> Each mode has its own H2 file under {@code <data dir>/data/}, so demo data
 *       never mixes with real data.</li>
 *   <li><b>Runs.</b> One at a time, on a dedicated thread. A new run is refused while one is in
 *       progress; settings changes apply from the next run.</li>
 *   <li><b>Demo mode.</b> Starts the built-in fake vendor API on a free local port. The scenario's
 *       reference time is fixed on first use and saved, so the synthetic motors keep degrading
 *       consistently across restarts and each new day brings new samples.</li>
 * </ul>
 */
public final class CollectorService implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(CollectorService.class.getName());

    /** Result of {@link #startRun()}. */
    public enum StartResult {
        /** The run was queued. */
        STARTED,
        /** Another run is in progress, or the app is closing. */
        ALREADY_RUNNING,
        /** The settings are incomplete or invalid; see {@link ProgressTracker.Progress#lastSummary()}. */
        INVALID_SETTINGS
    }

    /**
     * Outcome of a connection check.
     *
     * @param ok        whether login and the plant request succeeded and all monitors exist
     * @param message   human-readable result, empty if there are problems
     * @param found     configured monitors present in the plant
     * @param missing   configured monitors not present in the plant
     * @param problems  what is wrong with the settings; the API is only asked if there is nothing
     */
    public record ConnectionCheck(boolean ok, String message, List<Integer> found, List<Integer> missing,
                                  List<String> problems) { }

    /**
     * General state for the status bar.
     *
     * @param mode          current mode
     * @param dataDirectory where settings and databases live
     * @param running       whether a run is in progress
     * @param runId         id of the current or last run since the app was started
     * @param nextRun       next scheduled run, if the schedule is enabled
     */
    public record Status(Mode mode, Path dataDirectory, boolean running, Optional<String> runId,
                         Optional<ZonedDateTime> nextRun) { }

    /** Gets an export once it is complete. */
    @FunctionalInterface
    public interface ExportReceiver {
        void accept(Path csv) throws IOException;
    }

    private final Path dataDirectory;
    private final SettingsStore settings;
    private final PresetStore presets;
    private final Clock clock;
    private final ProgressTracker progress = new ProgressTracker();
    private final ExecutorService runner = Executors.newSingleThreadExecutor(r -> new Thread(r, "collection-run"));
    final Object lock = new Object(); // not private, because a test has to hold it

    private boolean busy;
    private CollectionJob job;
    private JdbcMotorDataRepository repository;
    private Mode repositoryMode;
    private FakeMonitoringServer demoServer;
    private String demoKey;
    private DailyScheduler scheduler;

    /**
     * @param dataDirectory where settings and databases are kept; created if missing
     * @param clock         source of "now" for collection and the demo scenario
     */
    public CollectorService(Path dataDirectory, Clock clock) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.settings = SettingsStore.in(dataDirectory);
        this.presets = new PresetStore(dataDirectory.resolve("presets.json"));
        synchronized (lock) {
            repositoryFor(SettingsStore.mode(settings.load()));
        }
        applySchedule();
    }

    // ─── Runs ────────────────────────────────────────────────────────────────────

    /**
     * Starts a collection run in the background with the current settings.
     *
     * @return whether the run was started
     */
    public StartResult startRun() {
        synchronized (lock) {
            if (busy || runner.isShutdown()) {
                return StartResult.ALREADY_RUNNING;
            }
            Map<String, String> s = settings.load();
            try {
                JdbcMotorDataRepository repo = repositoryFor(SettingsStore.mode(s));
                CollectionJob next = buildJob(s, repo);
                busy = true;
                job = next;
                runner.execute(() -> run(next, repo));
                return StartResult.STARTED;
            } catch (ConfigException e) {
                progress.runAborted("INVALID_SETTINGS", e.getMessage());
                return StartResult.INVALID_SETTINGS;
            }
        }
    }

    private void run(CollectionJob next, JdbcMotorDataRepository repo) {
        try {
            next.run(RunListener.all(progress, new RunHistoryListener(repo)));
        } catch (RuntimeException | Error e) {
            LOG.log(System.Logger.Level.ERROR, "collection run failed unexpectedly", e);
            progress.runAborted("FAILED", "Run failed unexpectedly: " + e);
        } finally {
            synchronized (lock) {
                busy = false;
            }
        }
    }

    /** @return current progress */
    public ProgressTracker.Progress progress() {
        return progress.snapshot();
    }

    /** @return mode, data directory, current or last run and next scheduled run */
    public Status status() {
        synchronized (lock) {
            return new Status(SettingsStore.mode(settings.load()), dataDirectory, busy, progress.snapshot().runId(),
                scheduler == null ? Optional.empty() : scheduler.nextRunTime());
        }
    }

    // ─── Reads ───────────────────────────────────────────────────────────────────

    /** @return monitors of the current mode's database */
    public List<MonitorSummary> monitors() {
        return reader().monitors();
    }

    /**
     * @param monitorId monitor id
     * @param limit     maximum snapshots
     * @return status snapshots, newest first
     */
    public List<StatusSnapshot> statusHistory(int monitorId, int limit) {
        return reader().statusHistory(monitorId, limit);
    }

    /**
     * @param limit maximum runs
     * @return recent runs, newest first
     */
    public List<RunRecord> runs(int limit) {
        return reader().recentRuns(limit);
    }

    /**
     * Chart data for one monitor over all collected time.
     *
     * @param monitorId monitor id
     * @param features  features to plot
     * @param maxPoints upper bound on points
     * @return the downsampled series
     */
    public Series series(int monitorId, List<ComputedFeature> features, int maxPoints) {
        List<DatasetRow> rows = new ArrayList<>();
        TimeWindow all = new TimeWindow(Instant.EPOCH, clock.instant().plus(Duration.ofDays(1)));
        reader().query(new DatasetQuery(List.of(monitorId), all, features, OptionalInt.empty()), rows::add);
        return Series.downsample(features, rows, maxPoints);
    }

    /**
     * The strips of one measurement.
     *
     * @param monitorIds monitors, or empty for all
     * @param feature    measurement
     * @param from       start of the strips
     * @param maxPoints  upper bound on points per strip
     * @return one strip per monitor
     */
    public List<Strip> strips(List<Integer> monitorIds, ComputedFeature feature, Instant from, int maxPoints) {
        JdbcMotorDataRepository store = reader();
        List<Integer> ids = monitorIds.isEmpty() ? store.monitors().stream().map(MonitorSummary::monitorId).toList() : monitorIds;
        if (ids.isEmpty()) { // nothing has been collected yet
            return List.of();
        }
        TimeWindow window = new TimeWindow(from.minus(Strip.WEEK), clock.instant().plus(Duration.ofDays(1)));
        Map<Integer, List<Strip.Sample>> samples = new HashMap<>();
        store.query(new DatasetQuery(ids, window, List.of(feature), OptionalInt.empty()), row -> addSample(samples, row, 0));
        return strips(ids, samples, from, maxPoints);
    }

    private static void addSample(Map<Integer, List<Strip.Sample>> samples, DatasetRow row, int column) {
        samples.computeIfAbsent(row.monitorId(), id -> new ArrayList<>()).add(new Strip.Sample(row.time(), row.values().get(column)));
    }

    private static List<Strip> strips(List<Integer> monitorIds, Map<Integer, List<Strip.Sample>> samples, Instant from, int maxPoints) {
        return monitorIds.stream().map(id -> Strip.of(id, samples.getOrDefault(id, List.of()), from, maxPoints)).toList();
    }

    // ─── Datasets ────────────────────────────────────────────────────────────────

    /**
     * Runs a dataset and keeps its first rows.
     *
     * @param spec  the selection
     * @param limit maximum rows to keep in {@code rows}
     * @param rows  receives the first {@code limit} output rows
     * @return counts over the whole dataset
     */
    public DatasetPipeline.Stats preview(DatasetSpec spec, int limit, List<DatasetRow> rows) {
        MotorDataReaderAndExclusions store = store();
        return DatasetPipeline.run(store.reader(), spec, store.exclusions(spec), row -> {
            if (rows.size() < limit) {
                rows.add(row);
            }
        });
    }

    /**
     * Exports a dataset as CSV. Rows go to a draft in the data folder first, so that a failing export
     * neither touches the file it was going to replace nor passes for a complete one.
     *
     * @param spec     the selection
     * @param format   separator and decimal mark
     * @param receiver gets the complete draft, which is private to the user and deleted afterwards
     * @throws IOException if a file cannot be written
     */
    public void export(DatasetSpec spec, CsvWriter.Format format, ExportReceiver receiver) throws IOException {
        Path draft = Files.createTempFile(dataDirectory, ".export-", ".csv");
        try {
            try (Writer out = Files.newBufferedWriter(draft, StandardCharsets.UTF_8)) {
                MotorDataReaderAndExclusions store = store();
                CsvWriter csv = new CsvWriter(out, format, spec.features());
                DatasetPipeline.run(store.reader(), spec, store.exclusions(spec), csv::write);
            }
            receiver.accept(draft);
        } finally {
            Files.deleteIfExists(draft);
        }
    }

    /**
     * Copies a finished draft, or leaves no file at all if that fails half-way, as on a full disk. Not
     * moved, because the draft is private to the user and the export is an ordinary file.
     */
    static void copyAll(Path draft, Path target) throws IOException {
        OutputStream out = Files.newOutputStream(target); // if this fails, the target is still as it was
        try (out) {
            Files.copy(draft, out);
        } catch (IOException e) {
            Files.deleteIfExists(target);
            throw e;
        }
    }

    /**
     * Chart data of a dataset for one of its monitors. The pipeline runs with every selected column,
     * so rules, the change filter and incomplete-row dropping keep exactly the rows the export
     * would; only the plotted columns are then kept and downsampled.
     *
     * @param spec      the selection
     * @param monitorId one of the selected monitors
     * @param plot      one or two of the selected columns to plot
     * @param maxPoints upper bound on points
     * @return the series of the plotted columns
     */
    public Series datasetSeries(DatasetSpec spec, int monitorId, List<ComputedFeature> plot, int maxPoints) {
        if (!spec.monitorIds().contains(monitorId)) {
            throw new IllegalArgumentException("monitor " + monitorId + " is not part of the selection");
        }
        if (plot.isEmpty() || plot.size() > 2) {
            throw new IllegalArgumentException("plot one or two columns");
        }
        int[] index = new int[plot.size()];
        for (int i = 0; i < index.length; i++) {
            index[i] = spec.features().indexOf(plot.get(i));
            if (index[i] < 0) {
                throw new IllegalArgumentException("column " + plot.get(i).apiName() + " is not selected");
            }
        }
        DatasetSpec one = new DatasetSpec(List.of(monitorId), spec.from(), spec.to(), spec.features(), spec.rules(),
            spec.dropIncomplete(), spec.sampling(), spec.changeFilter(), spec.applyManualExclusions());
        List<DatasetRow> rows = new ArrayList<>();
        MotorDataReaderAndExclusions store = store();
        DatasetPipeline.run(store.reader(), one, store.exclusions(one), r -> {
            List<Double> values = new ArrayList<>(index.length);
            for (int i : index) {
                values.add(r.values().get(i));
            }
            rows.add(new DatasetRow(r.monitorId(), r.time(), values));
        });
        return Series.downsample(plot, rows, maxPoints);
    }

    /**
     * The strips of a dataset, made of exactly the rows that its export has.
     *
     * @param spec      the selection
     * @param feature   one of the selected columns
     * @param maxPoints upper bound on points per strip
     * @return one strip per selected monitor
     */
    public List<Strip> datasetStrips(DatasetSpec spec, ComputedFeature feature, int maxPoints) {
        int column = spec.features().indexOf(feature);
        if (column < 0) {
            throw new IllegalArgumentException("column " + feature.apiName() + " is not selected");
        }
        MotorDataReaderAndExclusions store = store();
        Map<Integer, List<Strip.Sample>> samples = new HashMap<>();
        DatasetPipeline.run(store.reader(), spec, store.exclusions(spec), row -> addSample(samples, row, column));
        return strips(spec.monitorIds(), samples, Instant.EPOCH, maxPoints);
    }

    /**
     * @param monitorIds monitors, or empty for all
     * @return manual exclusions of the current mode's database
     */
    public List<SampleExclusion> exclusions(List<Integer> monitorIds) {
        return reader().exclusions(monitorIds);
    }

    /**
     * @param monitorId monitor id
     * @param window    excluded range
     * @param reason    why
     * @return the stored exclusion
     */
    public SampleExclusion addExclusion(int monitorId, TimeWindow window, String reason) {
        return reader().addExclusion(monitorId, window, reason, clock.instant());
    }

    /**
     * @param id exclusion id
     * @return whether it existed
     */
    public boolean removeExclusion(long id) {
        return reader().removeExclusion(id);
    }

    /** @return saved dataset presets in saving order */
    public List<PresetStore.Preset> presets() {
        return presets.list();
    }

    /**
     * @param name preset name
     * @param spec selection to save
     * @return the saved preset
     */
    public PresetStore.Preset savePreset(String name, DatasetSpec spec) {
        return presets.save(name, spec, clock.instant());
    }

    /**
     * @param name preset name
     * @return whether it existed
     */
    public boolean deletePreset(String name) {
        return presets.delete(name);
    }

    /** The repository of the current mode, captured once per dataset so reads are consistent. */
    private record MotorDataReaderAndExclusions(JdbcMotorDataRepository reader) {
        List<SampleExclusion> exclusions(DatasetSpec spec) {
            return spec.applyManualExclusions() ? reader.exclusions(spec.monitorIds()) : List.of();
        }
    }

    private MotorDataReaderAndExclusions store() {
        return new MotorDataReaderAndExclusions(reader());
    }

    // ─── Settings ────────────────────────────────────────────────────────────────

    /**
     * Settings for display; secrets are replaced by {@code ""} and an {@code <key>-set} flag.
     *
     * @return settings in display order
     */
    public Map<String, String> settingsForDisplay() {
        Map<String, String> s = new LinkedHashMap<>(settings.load());
        for (String key : SettingsStore.SECRET_KEYS) {
            boolean set = !s.getOrDefault(key, "").isEmpty();
            s.put(key, "");
            s.put(key + "-set", String.valueOf(set));
        }
        return s;
    }

    /**
     * Validates and saves settings; the schedule is updated immediately, the mode on the next read or run.
     *
     * @param changes keys and new values
     * @return problems; empty if saved
     */
    public List<String> updateSettings(Map<String, String> changes) {
        List<String> problems = settings.update(changes);
        if (problems.isEmpty()) {
            applySchedule();
        }
        return problems;
    }

    /** @return the saved UI language, one of {@link SettingsStore#LANGUAGES} */
    public String language() {
        return settings.load().get("ui.language");
    }

    /**
     * Saves the UI language without touching or re-validating the other settings.
     *
     * @param language one of {@link SettingsStore#LANGUAGES}
     * @return problems; empty if saved
     */
    public List<String> setLanguage(String language) {
        return settings.setLanguage(language);
    }

    /**
     * Checks that the API is reachable with the given (unsaved) changes applied to the current settings.
     *
     * @param changes candidate changes, e.g. the form's current values
     * @return the result
     */
    public ConnectionCheck testConnection(Map<String, String> changes) {
        List<String> problems = new ArrayList<>();
        Map<String, String> s = settings.merge(changes, problems);
        if (!problems.isEmpty()) {
            return new ConnectionCheck(false, "", List.of(), List.of(), problems);
        }
        try {
            MonitoringApi api;
            CollectionConfig config;
            if (SettingsStore.mode(s) == Mode.DEMO) {
                synchronized (lock) {
                    api = demoApi(s);
                    config = demoConfig(s);
                }
            } else {
                AppConfig app = SettingsStore.apiConfig(s);
                api = HttpMonitoringApi.create(app.api());
                config = app.collection();
            }
            Plant plant = api.fetchPlant(config.plantId());
            List<Integer> found = config.monitorIds().stream().filter(id -> plant.locate(id).isPresent()).toList();
            List<Integer> missing = config.monitorIds().stream().filter(id -> plant.locate(id).isEmpty()).toList();
            String message = "Connected to plant " + plant.id() + (plant.name() == null ? "" : " (" + plant.name() + ")")
                + ": " + found.size() + " of " + config.monitorIds().size() + " monitors found"
                + (missing.isEmpty() ? "" : ", missing " + missing);
            return new ConnectionCheck(missing.isEmpty(), message, found, missing, List.of());
        } catch (ApiException e) {
            return new ConnectionCheck(false, e.getMessage(), List.of(), List.of(), List.of());
        }
    }

    // ─── Wiring ──────────────────────────────────────────────────────────────────

    private JdbcMotorDataRepository reader() {
        synchronized (lock) {
            return busy ? repository : repositoryFor(SettingsStore.mode(settings.load()));
        }
    }

    /** Opens the mode's database, closing the other one. Caller holds {@link #lock}. */
    private JdbcMotorDataRepository repositoryFor(Mode mode) {
        if (repository == null || repositoryMode != mode) {
            if (repository != null) {
                repository.close();
            }
            repository = H2Database.file(dataDirectory.resolve("data").resolve(mode == Mode.DEMO ? "demo" : "collector"));
            repositoryMode = mode;
        }
        return repository;
    }

    /** Caller holds {@link #lock}. */
    private CollectionJob buildJob(Map<String, String> s, JdbcMotorDataRepository repo) {
        if (SettingsStore.mode(s) == Mode.DEMO) {
            return new CollectionJob(demoApi(s), repo, demoConfig(s), 8, clock, Optional.empty());
        }
        AppConfig app = SettingsStore.apiConfig(s);
        return new CollectionJob(HttpMonitoringApi.create(app.api()), repo, app.collection(),
            app.api().maxConcurrentRequests(), clock, Optional.empty());
    }

    /** Starts or reuses the fake API for the current demo settings. Caller holds {@link #lock}. */
    private MonitoringApi demoApi(Map<String, String> s) {
        Instant reference = demoReferenceTime(s);
        int monitors = Integer.parseInt(s.get("demo.monitors"));
        long seed = Long.parseLong(s.get("demo.seed"));
        String key = monitors + "/" + seed + "/" + reference;
        if (demoServer == null || !key.equals(demoKey)) {
            if (demoServer != null) {
                demoServer.close();
            }
            SyntheticFleet fleet = SyntheticFleet.create(1, demoMonitorIds(monitors), SyntheticFleet.Options.defaults(seed, reference));
            try {
                demoServer = FakeMonitoringServer.start(fleet, clock, "demo", "demo");
            } catch (IOException e) {
                throw new UncheckedIOException("cannot start the demo API", e);
            }
            demoKey = key;
        }
        return new HttpMonitoringApi(demoServer.baseUri(), "demo", "demo", HttpClient.newHttpClient(),
            Duration.ofSeconds(30), RetryPolicy.defaults(3), Thread::sleep, RetryPolicy.jitter());
    }

    private CollectionConfig demoConfig(Map<String, String> s) {
        Instant reference = demoReferenceTime(s);
        int days = Integer.parseInt(s.get("demo.history-days"));
        return new CollectionConfig(1, demoMonitorIds(Integer.parseInt(s.get("demo.monitors"))),
            LocalDate.ofInstant(reference.minus(Duration.ofDays(days)), ZoneOffset.UTC),
            Duration.ofDays(3), Duration.ofDays(30), Duration.ofMinutes(10));
    }

    private Instant demoReferenceTime(Map<String, String> s) {
        String saved = s.getOrDefault("demo.reference-time", "");
        if (!saved.isEmpty()) {
            return Instant.parse(saved);
        }
        Instant now = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        settings.put("demo.reference-time", now.toString());
        s.put("demo.reference-time", now.toString());
        return now;
    }

    static List<Integer> demoMonitorIds(int count) {
        return IntStream.rangeClosed(1001, 1000 + count).boxed().toList();
    }

    private void applySchedule() {
        synchronized (lock) {
            Map<String, String> s = settings.load();
            if (scheduler != null) {
                scheduler.stop(); // not close(): its thread may be waiting for this lock
                scheduler = null;
            }
            if (Boolean.parseBoolean(s.get("schedule.enabled"))) {
                scheduler = new DailyScheduler(LocalTime.parse(s.get("schedule.daily-time")), ZoneId.of(s.get("schedule.zone")),
                    clock, this::startRun);
                scheduler.start();
            }
        }
    }

    /**
     * Stops the schedule and a running collection, then closes the database. What the collection has
     * saved so far is kept, and the next one continues from there.
     */
    @Override
    public void close() {
        synchronized (lock) {
            if (scheduler != null) {
                scheduler.stop();
            }
            if (job != null) {
                job.stop();
            }
            runner.shutdown();
        }
        try {
            if (!runner.awaitTermination(30, TimeUnit.SECONDS)) { // normally immediate: only a database write may still run
                runner.shutdownNow();
            }
        } catch (InterruptedException e) {
            runner.shutdownNow();
            Thread.currentThread().interrupt();
        }
        synchronized (lock) {
            if (demoServer != null) {
                demoServer.close();
            }
            if (repository != null) {
                repository.close();
            }
        }
    }
}
