package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.collect.RunListener;
import io.github.efecaginyildirim.collector.collect.RunReport;
import io.github.efecaginyildirim.collector.collect.RunReport.MonitorOutcome;
import io.github.efecaginyildirim.collector.time.TimeWindow;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Turns {@link RunListener} events into a snapshot the user interface can poll.
 *
 * <p>Thread-safe: events arrive from the run thread and from fetch workers, snapshots are read by
 * HTTP handler threads.
 */
public final class ProgressTracker implements RunListener {

    /**
     * Progress of one monitor.
     *
     * @param monitorId monitor id
     * @param state     {@code waiting}, {@code fetching} or {@code done}
     * @param chunks    planned chunks, oldest first (none until planned)
     * @param newRows   rows that did not exist before this run, once done
     * @param outcome   final outcome once done
     * @param error     error message of a failed or partial monitor
     */
    public record MonitorProgress(int monitorId, String state, List<ChunkProgress> chunks, int newRows,
                                  Optional<String> outcome, Optional<String> error) {

        /** @return finished chunks, successful or not */
        public int chunksDone() {
            return (int) chunks.stream().filter(c -> c.state().equals("done") || c.state().equals("failed")).count();
        }
    }

    /**
     * Progress of one time range of a monitor.
     *
     * @param window the time range
     * @param state  {@code waiting}, {@code fetching}, {@code done} or {@code failed}
     */
    public record ChunkProgress(TimeWindow window, String state) { }

    /**
     * A consistent snapshot.
     *
     * @param running     whether a run is in progress
     * @param runId       id of the current or last run
     * @param startedAt   start of the current or last run
     * @param monitors    per-monitor progress of the current or last run
     * @param lastStatus  status of the last finished run
     * @param lastSummary summary of the last finished run
     */
    public record Progress(boolean running, Optional<String> runId, Optional<Instant> startedAt,
                           List<MonitorProgress> monitors, Optional<String> lastStatus, Optional<String> lastSummary) {

        /** @return chunks planned so far over all monitors */
        public int chunksTotal() {
            return monitors.stream().mapToInt(m -> m.chunks().size()).sum();
        }

        /** @return chunks finished so far over all monitors */
        public int chunksDone() {
            return monitors.stream().mapToInt(MonitorProgress::chunksDone).sum();
        }
    }

    private static final class MonitorState {
        String state = "waiting";
        final Map<TimeWindow, String> chunks = new LinkedHashMap<>();
        int newRows;
        String outcome;
        String error;
    }

    private boolean running;
    private String runId;
    private Instant startedAt;
    private final Map<Integer, MonitorState> monitors = new LinkedHashMap<>();
    private String lastStatus;
    private String lastSummary;

    @Override
    public synchronized void runStarted(String id, Instant start, List<Integer> monitorIds) {
        running = true;
        runId = id;
        startedAt = start;
        monitors.clear();
        monitorIds.forEach(m -> monitors.put(m, new MonitorState()));
    }

    @Override
    public synchronized void monitorPlanned(int monitorId, List<TimeWindow> chunks) {
        chunks.forEach(chunk -> monitors.get(monitorId).chunks.put(chunk, "waiting"));
    }

    @Override
    public synchronized void chunkStarted(int monitorId, TimeWindow chunk) {
        MonitorState s = monitors.get(monitorId);
        s.state = "fetching";
        s.chunks.put(chunk, "fetching");
    }

    @Override
    public synchronized void chunkFinished(int monitorId, TimeWindow chunk, boolean ok) {
        monitors.get(monitorId).chunks.put(chunk, ok ? "done" : "failed");
    }

    @Override
    public synchronized void monitorFinished(MonitorOutcome outcome) {
        MonitorState s = monitors.get(outcome.monitorId());
        s.state = "done";
        s.newRows = outcome.newRows();
        s.outcome = outcome.outcome().name();
        s.error = outcome.error().orElse(null);
    }

    @Override
    public synchronized void runFinished(RunReport report) {
        running = false;
        lastStatus = report.status().name();
        lastSummary = report.summary();
    }

    /**
     * Records that a run could not start or ended abnormally.
     *
     * @param status  status to show, e.g. {@code FAILED}
     * @param summary explanation
     */
    public synchronized void runAborted(String status, String summary) {
        running = false;
        lastStatus = status;
        lastSummary = summary;
    }

    /** @return the current snapshot */
    public synchronized Progress snapshot() {
        List<MonitorProgress> list = new ArrayList<>();
        monitors.forEach((id, s) -> list.add(new MonitorProgress(id, s.state,
            s.chunks.entrySet().stream().map(c -> new ChunkProgress(c.getKey(), c.getValue())).toList(), s.newRows,
            Optional.ofNullable(s.outcome), Optional.ofNullable(s.error))));
        return new Progress(running, Optional.ofNullable(runId), Optional.ofNullable(startedAt), List.copyOf(list),
            Optional.ofNullable(lastStatus), Optional.ofNullable(lastSummary));
    }
}
