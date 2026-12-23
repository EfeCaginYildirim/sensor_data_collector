package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.collect.RunReport;
import io.github.efecaginyildirim.collector.collect.RunReport.MonitorOutcome;
import io.github.efecaginyildirim.collector.collect.RunReport.Outcome;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import io.github.efecaginyildirim.collector.ui.ProgressTracker.ChunkProgress;
import io.github.efecaginyildirim.collector.ui.ProgressTracker.MonitorProgress;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ProgressTrackerTest {

    static final Instant T0 = Instant.parse("2025-01-01T00:00:00Z");

    @Test
    void progressFollowsTheRunLifecycle() {
        ProgressTracker t = new ProgressTracker();
        assertFalse(t.snapshot().running());

        t.runStarted("r1", T0, List.of(1, 2));
        List<TimeWindow> months = new TimeWindow(T0, T0.plus(Duration.ofDays(75))).split(Duration.ofDays(30));
        t.monitorPlanned(1, months);
        t.monitorPlanned(2, months);
        assertEquals(List.of("waiting", "waiting"), t.snapshot().monitors().stream().map(MonitorProgress::state).toList());

        for (TimeWindow month : months) { // each with two requests
            t.chunkStarted(1, month);
            t.chunkStarted(1, month);
        }
        t.chunkFinished(1, months.get(1), false);
        t.chunkFinished(1, months.get(0), true);
        ProgressTracker.Progress mid = t.snapshot();
        assertTrue(mid.running());
        assertEquals(6, mid.chunksTotal());
        assertEquals(2, mid.chunksDone());
        MonitorProgress first = mid.monitors().get(0);
        assertEquals("fetching", first.state());
        assertEquals(months, first.chunks().stream().map(ChunkProgress::window).toList(), "oldest first");
        assertEquals(List.of("done", "failed", "fetching"), first.chunks().stream().map(ChunkProgress::state).toList());
        assertEquals("waiting", mid.monitors().get(1).state());
        assertEquals(0, mid.monitors().get(1).newRows());

        t.monitorFinished(new MonitorOutcome(1, Outcome.PARTIAL, Optional.empty(), Optional.empty(), 0, 0, 0, 0, 0, Optional.of("x")));
        t.monitorFinished(MonitorOutcomeFixtures.collected(2));
        t.runFinished(new RunReport("r1", T0, Duration.ofSeconds(1), RunReport.Status.PARTIAL, Optional.empty(), List.of(), List.of()));

        ProgressTracker.Progress done = t.snapshot();
        assertFalse(done.running());
        assertEquals(Optional.of("PARTIAL"), done.lastStatus());
        assertEquals(Optional.of("x"), done.monitors().get(0).error());
        assertEquals(Optional.of("COLLECTED"), done.monitors().get(1).outcome());
        assertEquals(2, done.monitors().get(1).newRows());

        t.runStarted("r2", T0, List.of(3));
        assertEquals(List.of(3), t.snapshot().monitors().stream().map(MonitorProgress::monitorId).toList(),
            "a new run starts from a clean slate");
    }

    /** Small factory to keep the test readable. */
    static final class MonitorOutcomeFixtures {
        static MonitorOutcome collected(int id) {
            return new MonitorOutcome(id, Outcome.COLLECTED, Optional.empty(), Optional.empty(), 1, 1, 2, 0, 0, Optional.empty());
        }
    }
}
