package io.github.efecaginyildirim.collector.collect;

import io.github.efecaginyildirim.collector.api.MonitoringApi;
import io.github.efecaginyildirim.collector.api.MonitoringApi.ApiPage;
import io.github.efecaginyildirim.collector.collect.RunReport.MonitorOutcome;
import io.github.efecaginyildirim.collector.collect.RunReport.Outcome;
import io.github.efecaginyildirim.collector.collect.RunReport.Status;
import io.github.efecaginyildirim.collector.config.AppConfig.CollectionConfig;
import io.github.efecaginyildirim.collector.model.BasicFeature;
import io.github.efecaginyildirim.collector.model.ComputedFeatureSample;
import io.github.efecaginyildirim.collector.model.Plant;
import io.github.efecaginyildirim.collector.model.Plant.MonitorPlacement;
import io.github.efecaginyildirim.collector.persistence.MonitorBatch;
import io.github.efecaginyildirim.collector.persistence.MotorDataRepository;
import io.github.efecaginyildirim.collector.persistence.MotorDataRepository.SaveResult;
import io.github.efecaginyildirim.collector.time.TimeWindow;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * One collection run: plan a window per monitor, fetch it in parallel, save what is gap-free.
 *
 * <h2>Concurrency model</h2>
 * <ul>
 *   <li>Every monitor's window is split into chunks; each chunk needs two requests (basic and
 *       computed features). The requests run on virtual threads, and a fair {@link Semaphore} caps
 *       how many are in flight to protect the vendor's rate limit. Older chunks are submitted
 *       first, so they tend to finish first.</li>
 *   <li>The calling thread is the only writer. It saves monitors in the order they finish, so
 *       database work overlaps with the remaining downloads and no write contention arises.</li>
 *   <li>What has been fetched stays in memory until it is saved, or until the end of the run if there
 *       is a snapshot to write. Therefore only two monitors are in progress at a time, or more if two
 *       are not enough to keep all request slots busy: a slow database slows the downloads down
 *       instead of filling the memory.</li>
 *   <li>A run has a deadline. Monitors not finished by then are reported as failed and their
 *       requests are interrupted; nothing partial is written for them.</li>
 *   <li>{@link #stop()} ends a run early in the same way. The calling thread is only ever
 *       interrupted while it waits for the network, never while it writes to the database.</li>
 * </ul>
 *
 * <h2>Gap-free guarantee</h2>
 * If chunk {@code k} of a monitor fails, only chunks {@code 0..k-1} are saved, and the watermark
 * moves to the end of chunk {@code k-1}. Later chunks are discarded even if they succeeded, since
 * saving them would move the watermark past a hole. The next run resumes at the watermark.
 *
 * <p>Instances are reusable but not re-entrant: a second concurrent {@link #run()} is rejected.
 */
public final class CollectionJob {

    private static final System.Logger LOG = System.getLogger(CollectionJob.class.getName());
    private static final String STOPPED = "run stopped";

    private final MonitoringApi api;
    private final MotorDataRepository repository;
    private final CollectionConfig config;
    private final WindowPlanner planner;
    private final int maxConcurrentRequests;
    private final Clock clock;
    private final Optional<SnapshotWriter> snapshots;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Object stopLock = new Object();
    private boolean stopped;
    private Thread waitingForNetwork;

    /**
     * @param api                   vendor API client
     * @param repository            storage
     * @param config                what to collect
     * @param maxConcurrentRequests cap on in-flight API requests; at least 1
     * @param clock                 source of "now"
     * @param snapshots             optional JSON archive of each run
     */
    public CollectionJob(MonitoringApi api, MotorDataRepository repository, CollectionConfig config,
                         int maxConcurrentRequests, Clock clock, Optional<SnapshotWriter> snapshots) {
        this.api = Objects.requireNonNull(api, "api");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.config = Objects.requireNonNull(config, "config");
        this.planner = new WindowPlanner(config.initialStartDate(), config.overlap());
        if (maxConcurrentRequests < 1) {
            throw new IllegalArgumentException("maxConcurrentRequests must be >= 1");
        }
        this.maxConcurrentRequests = maxConcurrentRequests;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
    }

    /**
     * Executes one run without progress reporting.
     *
     * @return the run report
     * @throws IllegalStateException if another run of this job is in progress
     * @see #run(RunListener)
     */
    public RunReport run() {
        return run(RunListener.NONE);
    }

    /**
     * Executes one run. Never throws for API or storage failures; they are reported per monitor.
     *
     * @param listener receives progress events; exceptions it throws are logged and ignored
     * @return the run report
     * @throws IllegalStateException if another run of this job is in progress
     */
    public RunReport run(RunListener listener) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("a collection run is already in progress");
        }
        try {
            return doRun(new SafeListener(Objects.requireNonNull(listener, "listener")));
        } finally {
            running.set(false);
        }
    }

    /**
     * Stops this job for good, for example because the app is closing. Returns at once; a run in
     * progress then finishes the monitor it is saving, interrupts its open requests and reports the
     * remaining monitors as failed. Their next run, by a new job, resumes where the data ends.
     */
    public void stop() {
        synchronized (stopLock) {
            stopped = true;
            if (waitingForNetwork != null) {
                waitingForNetwork.interrupt();
            }
        }
    }

    /** @return whether a run is in progress */
    public boolean isRunning() {
        return running.get();
    }

    // ─── Internals ───────────────────────────────────────────────────────────────

    private record MonitorPlan(MonitorPlacement placement, TimeWindow window, Optional<Instant> watermark,
                               List<TimeWindow> chunks) {
        int monitorId() {
            return placement.monitor().id();
        }
    }

    private record ChunkResult(TimeWindow window, ApiPage<BasicFeature> basic,
                               ApiPage<ComputedFeatureSample> computed, Throwable error) {
        boolean ok() {
            return error == null;
        }
    }

    private record MonitorFetch(MonitorPlan plan, List<ChunkResult> chunks, Throwable error) { }

    private interface NetworkWait<T> {
        T get() throws InterruptedException;
    }

    /** Waits for the network on the calling thread; the only place where {@link #stop()} may interrupt it. */
    private <T> T interruptibly(NetworkWait<T> wait) throws InterruptedException {
        synchronized (stopLock) {
            if (stopped) {
                throw new InterruptedException(STOPPED);
            }
            waitingForNetwork = Thread.currentThread();
        }
        try {
            return wait.get();
        } finally {
            synchronized (stopLock) {
                waitingForNetwork = null;
                if (stopped) {
                    Thread.interrupted(); // our own interrupt must not reach the database code that follows
                }
            }
        }
    }

    private boolean isStopped() {
        synchronized (stopLock) {
            return stopped;
        }
    }

    private RunReport doRun(SafeListener listener) {
        String runId = UUID.randomUUID().toString().substring(0, 8);
        long startNanos = System.nanoTime();
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        LOG.log(System.Logger.Level.INFO, () -> "Run " + runId + " started for " + config.monitorIds().size() + " monitors");
        listener.runStarted(runId, now, config.monitorIds());

        Plant plant;
        try {
            plant = interruptibly(() -> api.fetchPlant(config.plantId()));
        } catch (RuntimeException | InterruptedException e) {
            String reason = isStopped() ? STOPPED : "fetching plant " + config.plantId() + " failed: " + e.getMessage();
            List<MonitorOutcome> outcomes = config.monitorIds().stream()
                .map(id -> MonitorOutcome.failed(id, Optional.empty(), Optional.empty(), "plant hierarchy unavailable"))
                .toList();
            outcomes.forEach(listener::monitorFinished);
            return finish(runId, now, startNanos, Status.FAILED, Optional.of(reason), outcomes, List.of(), List.of(), listener);
        }

        Map<Integer, MonitorOutcome> outcomes = new LinkedHashMap<>();
        List<MonitorBatch> saved = new ArrayList<>();
        long deadline = startNanos + config.runDeadline().toNanos();
        Deque<MonitorPlan> waiting = new ArrayDeque<>();
        for (int id : config.monitorIds()) {
            planMonitor(id, plant, now, outcomes, listener).ifPresent(waiting::add);
        }

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Semaphore permits = new Semaphore(maxConcurrentRequests, true);
            BlockingQueue<MonitorFetch> finished = new LinkedBlockingQueue<>();
            Map<Integer, MonitorPlan> pending = new LinkedHashMap<>(); // being fetched, or fetched but not saved
            Runnable fetchMore = () -> {
                while (!waiting.isEmpty() && (pending.size() < 2 || chunks(pending.values()) < maxConcurrentRequests)) {
                    MonitorPlan plan = waiting.remove();
                    pending.put(plan.monitorId(), plan);
                    fetch(plan, executor, permits, listener).whenComplete((chunks, error) ->
                        finished.add(new MonitorFetch(plan, chunks, error)));
                }
            };

            String abortReason = null;
            fetchMore.run();
            while (!pending.isEmpty()) {
                long remaining = deadline - System.nanoTime();
                MonitorFetch f;
                try {
                    f = remaining > 0 ? interruptibly(() -> finished.poll(remaining, TimeUnit.NANOSECONDS)) : null;
                } catch (InterruptedException e) {
                    if (isStopped()) {
                        abortReason = STOPPED;
                    } else {
                        Thread.currentThread().interrupt();
                        abortReason = "run interrupted";
                    }
                    break;
                }
                if (f == null) {
                    abortReason = "run deadline of " + config.runDeadline() + " exceeded";
                    break;
                }
                pending.remove(f.plan().monitorId());
                fetchMore.run(); // so that fetching goes on while this monitor is saved
                MonitorOutcome outcome = persist(f, now, saved);
                outcomes.put(outcome.monitorId(), outcome);
                listener.monitorFinished(outcome);
                LOG.log(System.Logger.Level.INFO, () -> "Run " + runId + ": monitor " + outcome.monitorId() + " " + outcome.outcome());
            }
            if (!pending.isEmpty()) {
                executor.shutdownNow();
                waiting.forEach(p -> pending.put(p.monitorId(), p));
                for (MonitorPlan p : pending.values()) {
                    MonitorOutcome outcome = MonitorOutcome.failed(p.monitorId(), Optional.of(p.window()), p.watermark(), abortReason);
                    outcomes.put(p.monitorId(), outcome);
                    listener.monitorFinished(outcome);
                }
            }
        }

        List<MonitorOutcome> ordered = config.monitorIds().stream().map(outcomes::get).toList();
        return finish(runId, now, startNanos, RunReport.statusOf(ordered), Optional.empty(), ordered, saved, List.of(), listener);
    }

    private Optional<MonitorPlan> planMonitor(int id, Plant plant, Instant now, Map<Integer, MonitorOutcome> outcomes,
                                              SafeListener listener) {
        Optional<MonitorPlan> plan = plan(id, plant, now, outcomes);
        plan.ifPresentOrElse(p -> listener.monitorPlanned(id, p.chunks()), () -> listener.monitorFinished(outcomes.get(id)));
        return plan;
    }

    private Optional<MonitorPlan> plan(int id, Plant plant, Instant now, Map<Integer, MonitorOutcome> outcomes) {
        Optional<MonitorPlacement> placement = plant.locate(id);
        if (placement.isEmpty()) {
            outcomes.put(id, MonitorOutcome.failed(id, Optional.empty(), Optional.empty(),
                "monitor " + id + " not found in plant " + plant.id()));
            return Optional.empty();
        }
        Optional<Instant> watermark;
        try {
            watermark = repository.watermark(id);
        } catch (RuntimeException e) {
            outcomes.put(id, MonitorOutcome.failed(id, Optional.empty(), Optional.empty(), "reading watermark failed: " + message(e)));
            return Optional.empty();
        }
        Optional<TimeWindow> window = planner.plan(watermark, now);
        if (window.isEmpty()) {
            outcomes.put(id, new MonitorOutcome(id, Outcome.UP_TO_DATE, Optional.empty(), watermark,
                0, 0, 0, 0, 0, Optional.empty()));
            return Optional.empty();
        }
        return Optional.of(new MonitorPlan(placement.get(), window.get(), watermark, window.get().split(config.chunk())));
    }

    private static int chunks(Collection<MonitorPlan> plans) {
        return plans.stream().mapToInt(p -> p.chunks().size()).sum();
    }

    private CompletableFuture<List<ChunkResult>> fetch(MonitorPlan plan, ExecutorService executor, Semaphore permits,
                                                       SafeListener listener) {
        int id = plan.monitorId();
        List<CompletableFuture<ChunkResult>> chunks = plan.chunks().stream().map(chunk -> {
            Runnable started = () -> listener.chunkStarted(id, chunk);
            CompletableFuture<ApiPage<BasicFeature>> basic = CompletableFuture.supplyAsync(
                () -> limited(permits, started, () -> api.fetchBasicFeatures(id, chunk)), executor);
            CompletableFuture<ApiPage<ComputedFeatureSample>> computed = CompletableFuture.supplyAsync(
                () -> limited(permits, started, () -> api.fetchComputedFeatures(id, chunk)), executor);
            return basic.thenCombine(computed, (b, c) -> new ChunkResult(chunk, b, c, null))
                .exceptionally(error -> new ChunkResult(chunk, null, null, unwrap(error)))
                .whenComplete((result, error) -> listener.chunkFinished(id, chunk, result != null && result.ok()));
        }).toList();
        return CompletableFuture.allOf(chunks.toArray(new CompletableFuture<?>[0]))
            .thenApply(done -> chunks.stream().map(CompletableFuture::join).toList());
    }

    private static <T> T limited(Semaphore permits, Runnable started, Supplier<T> call) {
        try {
            permits.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("interrupted while waiting for a request slot");
        }
        try {
            started.run();
            return call.get();
        } finally {
            permits.release();
        }
    }

    private MonitorOutcome persist(MonitorFetch f, Instant now, List<MonitorBatch> saved) {
        MonitorPlan plan = f.plan();
        int id = plan.monitorId();
        Optional<TimeWindow> planned = Optional.of(plan.window());
        if (f.error() != null) {
            return MonitorOutcome.failed(id, planned, plan.watermark(), message(unwrap(f.error())));
        }
        List<ChunkResult> chunks = f.chunks();
        int good = 0;
        while (good < chunks.size() && chunks.get(good).ok()) {
            good++;
        }
        if (good == 0) {
            return MonitorOutcome.failed(id, planned, plan.watermark(), message(chunks.get(0).error()));
        }

        List<BasicFeature> basic = new ArrayList<>();
        List<ComputedFeatureSample> computed = new ArrayList<>();
        int rejected = 0;
        int duplicates = 0;
        for (ChunkResult c : chunks.subList(0, good)) {
            basic.addAll(c.basic().items());
            computed.addAll(c.computed().items());
            rejected += c.basic().rejected() + c.computed().rejected();
            duplicates += c.basic().duplicates() + c.computed().duplicates();
        }
        TimeWindow covered = new TimeWindow(chunks.get(0).window().start(), chunks.get(good - 1).window().end());

        SaveResult result;
        try {
            MonitorBatch batch = new MonitorBatch(plan.placement(), now, covered, basic, computed);
            result = repository.save(batch);
            if (snapshots.isPresent()) {
                saved.add(batch);
            }
        } catch (RuntimeException e) {
            return MonitorOutcome.failed(id, planned, plan.watermark(), "saving failed: " + message(e));
        }

        Instant until = plan.watermark().filter(w -> w.isAfter(covered.end())).orElse(covered.end());
        boolean complete = good == chunks.size();
        Optional<String> error = complete ? Optional.empty() : Optional.of(
            "chunk " + chunks.get(good).window() + " failed: " + message(chunks.get(good).error())
                + "; saved up to " + covered.end());
        return new MonitorOutcome(id, complete ? Outcome.COLLECTED : Outcome.PARTIAL, planned, Optional.of(until),
            result.basicWritten(), result.computedWritten(), result.newRows(), rejected, duplicates, error);
    }

    private RunReport finish(String runId, Instant now, long startNanos, Status status, Optional<String> failure,
                             List<MonitorOutcome> outcomes, List<MonitorBatch> saved, List<String> warnings,
                             SafeListener listener) {
        List<String> allWarnings = new ArrayList<>(warnings);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
        RunReport report = new RunReport(runId, now, elapsed, status, failure, outcomes, allWarnings);
        if (snapshots.isPresent() && !saved.isEmpty()) {
            try {
                Path file = snapshots.get().write(report, saved);
                LOG.log(System.Logger.Level.INFO, () -> "Run " + runId + ": snapshot written to " + file);
            } catch (IOException | RuntimeException e) {
                allWarnings.add("snapshot could not be written: " + e.getClass().getSimpleName() + ": " + message(e));
                report = new RunReport(runId, now, elapsed, status, failure, outcomes, allWarnings);
            }
        }
        LOG.log(status == Status.SUCCESS ? System.Logger.Level.INFO : System.Logger.Level.WARNING, report.summary());
        listener.runFinished(report);
        return report;
    }

    /** Shields the run from listener failures. */
    private static final class SafeListener implements RunListener {
        private final RunListener delegate;

        SafeListener(RunListener delegate) {
            this.delegate = delegate;
        }

        private void guard(String event, Runnable call) {
            try {
                call.run();
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "RunListener." + event + " failed; ignored", e);
            }
        }

        @Override
        public void runStarted(String runId, Instant startedAt, List<Integer> monitorIds) {
            guard("runStarted", () -> delegate.runStarted(runId, startedAt, monitorIds));
        }

        @Override
        public void monitorPlanned(int monitorId, List<TimeWindow> chunks) {
            guard("monitorPlanned", () -> delegate.monitorPlanned(monitorId, chunks));
        }

        @Override
        public void chunkStarted(int monitorId, TimeWindow chunk) {
            guard("chunkStarted", () -> delegate.chunkStarted(monitorId, chunk));
        }

        @Override
        public void chunkFinished(int monitorId, TimeWindow chunk, boolean ok) {
            guard("chunkFinished", () -> delegate.chunkFinished(monitorId, chunk, ok));
        }

        @Override
        public void monitorFinished(MonitorOutcome outcome) {
            guard("monitorFinished", () -> delegate.monitorFinished(outcome));
        }

        @Override
        public void runFinished(RunReport report) {
            guard("runFinished", () -> delegate.runFinished(report));
        }
    }

    private static Throwable unwrap(Throwable t) {
        while ((t instanceof CompletionException || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static String message(Throwable t) {
        Throwable root = unwrap(t);
        String m = root.getMessage();
        if (root.getCause() != null && root.getCause() != root && root.getCause().getMessage() != null
                && (m == null || !m.contains(root.getCause().getMessage()))) {
            m = (m == null ? "" : m + ": ") + root.getCause().getMessage();
        }
        return m == null ? root.getClass().getSimpleName() : m;
    }
}
