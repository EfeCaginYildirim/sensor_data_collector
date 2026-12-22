package io.github.efecaginyildirim.collector.persistence;

import io.github.efecaginyildirim.collector.dataset.DatasetPipeline;
import io.github.efecaginyildirim.collector.dataset.DatasetSpec;
import io.github.efecaginyildirim.collector.dataset.Sampling;
import io.github.efecaginyildirim.collector.model.BasicFeature;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.model.ComputedFeatureSample;
import io.github.efecaginyildirim.collector.model.MonitorInfo;
import io.github.efecaginyildirim.collector.model.MonitorInfo.MonitorStatus;
import io.github.efecaginyildirim.collector.model.Plant;
import io.github.efecaginyildirim.collector.model.Plant.MonitorPlacement;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.MonitorSummary;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.StatusSnapshot;
import io.github.efecaginyildirim.collector.persistence.MotorDataRepository.SaveResult;
import io.github.efecaginyildirim.collector.persistence.RunHistory.RunRecord;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.StringJoiner;
import java.util.TimeZone;

import static io.github.efecaginyildirim.collector.persistence.Batches.T0;
import static io.github.efecaginyildirim.collector.persistence.Batches.batch;
import static io.github.efecaginyildirim.collector.persistence.Batches.placement;
import static org.junit.jupiter.api.Assertions.*;

/** What the repository has to do on every database it supports. A column without Unicode would lose the Ω in the texts. */
abstract class AbstractRepositoryTest {

    static final TimeWindow ALL = new TimeWindow(Instant.EPOCH, Instant.parse("2100-01-01T00:00:00Z"));

    JdbcMotorDataRepository repo;

    /** @return a repository on an empty database */
    abstract JdbcMotorDataRepository create() throws Exception;

    @BeforeEach
    void open() throws Exception {
        repo = create();
    }

    @AfterEach
    void close() {
        repo.close();
    }

    // ─── Writes and watermarks ───────────────────────────────────────────────────

    @Test
    void theNextStartLeavesTheDataAlone() {
        repo.save(batch(101, T0, 1));
        repo.initialize();
        assertEquals(1, repo.basicFeatures(101, ALL).size());
    }

    @Test
    void watermarkIsEmptyUntilTheFirstSaveAndThenTheWindowEnd() {
        assertTrue(repo.watermark(101).isEmpty());
        repo.save(batch(101, T0, 3));
        assertEquals(T0.plus(Duration.ofDays(3)), repo.watermark(101).orElseThrow());
        assertTrue(repo.watermark(102).isEmpty(), "watermarks are per monitor");
    }

    @Test
    void watermarkNeverMovesBackwards() {
        repo.save(batch(101, T0.plus(Duration.ofDays(5)), 2));
        repo.save(batch(101, T0, 2));
        assertEquals(T0.plus(Duration.ofDays(7)), repo.watermark(101).orElseThrow());
    }

    @Test
    void savingTheSameBatchTwiceIsIdempotent() {
        SaveResult first = repo.save(batch(101, T0, 3));
        SaveResult second = repo.save(batch(101, T0, 3));

        assertEquals(3, repo.basicFeatures(101, ALL).size());
        assertEquals(12, computed(101).size());
        assertEquals(15, first.newRows());
        assertEquals(new SaveResult(3, 3, 12, 12), second);
        assertEquals(0, second.newRows());
    }

    @Test
    void twoSavesAtTheSameInstantDoNotCollide() {
        // Found by this real-database test: two runs within one second used the same snapshot key.
        repo.save(batch(101, T0, 1));
        assertDoesNotThrow(() -> repo.save(batch(101, T0, 1)));
        assertEquals(1, repo.statusHistory(101, 10).size());
    }

    @Test
    void overlappingSaveReplacesOnlyTheOverlap() {
        repo.save(batch(101, T0, 5));
        SaveResult r = repo.save(batch(101, T0.plus(Duration.ofDays(3)), 4));

        assertEquals(7, repo.basicFeatures(101, ALL).size());
        assertEquals(new SaveResult(4, 2, 16, 8), r);
        assertEquals(T0.plus(Duration.ofDays(7)), repo.watermark(101).orElseThrow());
    }

    @Test
    void samplesThatDisappearedFromTheVendorAreRemovedInsideTheWindow() {
        repo.save(batch(101, T0, 3));
        TimeWindow window = new TimeWindow(T0, T0.plus(Duration.ofDays(3)));
        BasicFeature only = new BasicFeature(T0, "corrected", "{\"v\":1}", "{}", "{}");
        repo.save(new MonitorBatch(placement(101), window.end(), window, List.of(only), List.of()));

        assertEquals(List.of(only), repo.basicFeatures(101, ALL));
        assertTrue(computed(101).isEmpty());
    }

    @Test
    void aMonitorThatMovedGetsItsNewPlace() throws Exception {
        String places = "SELECT monitor_id, plant_id, area_id, area_name, machine_group_id, machine_group_name, "
            + "machine_id, machine_name, monitor_name, device_identifier, orientation_code FROM dbo.monitor";
        repo.save(batch(101, T0, 1));
        assertEquals(List.of("101 1 10 Hall A 20 Line 1 30 Motor M-01 Bearing DE SN-1 H"), select(places));

        MonitorInfo monitor = new MonitorInfo(101, "Bearing Ω", "SN-Ω", "Ω", MonitorStatus.UNKNOWN);
        Plant.Machine machine = new Plant.Machine(31, "Motor Ω", List.of(monitor));
        Plant.MachineGroup group = new Plant.MachineGroup(21, "Line Ω", List.of(machine));
        Plant.Area area = new Plant.Area(11, "Hall Ω", List.of(group));
        MonitorBatch next = batch(101, T0.plus(Duration.ofDays(1)), 1);
        repo.save(new MonitorBatch(new MonitorPlacement(2, area, group, machine, monitor), next.collectedAt(), next.window(),
            next.basic(), next.computed()));
        assertEquals(List.of("101 2 11 Hall Ω 21 Line Ω 31 Motor Ω Bearing Ω SN-Ω Ω"), select(places));
    }

    @Test
    void valuesRoundTripExactlyIncludingNullsAndUnicode() {
        Map<ComputedFeature, Double> values = new EnumMap<>(ComputedFeature.class);
        values.put(ComputedFeature.RPM, 1479.123456789);
        values.put(ComputedFeature.LOAD, 0.0);
        ComputedFeatureSample sample = new ComputedFeatureSample(T0.plusMillis(251), values);
        BasicFeature basic = new BasicFeature(T0, "bf-Ω", "{\"note\":\"" + "vibration Ω ".repeat(1_000) + "\"}", "{\"min\":\"Ω\"}", "{\"max\":\"Ω\"}");
        TimeWindow w = new TimeWindow(T0, T0.plusSeconds(60));

        repo.save(new MonitorBatch(placement(7), w.end(), w, List.of(basic), List.of(sample)));

        assertEquals(List.of(sample), computed(7), "millisecond time, exact double, 0.0 kept, missing stays missing");
        assertEquals(List.of(basic), repo.basicFeatures(7, ALL));
    }

    @Test
    void aLongHistoryIsWrittenInSeveralBatches() {
        MonitorBatch history = batch(101, T0, 300); // 1,200 computed samples, sent 1,000 at a time
        repo.save(history);
        assertEquals(history.basic(), repo.basicFeatures(101, ALL));
        assertEquals(history.computed(), computed(101));
    }

    @Test
    void timesAreStoredInUtcWhereverTheComputerIs() throws Exception {
        MonitorBatch night = batch(101, Instant.parse("2025-03-30T02:30:00Z"), 1); // no clock in Paris showed 02:30 that night
        RunRecord run = new RunRecord("a", night.window().start(), Duration.ofMillis(1200), "SUCCESS", Optional.empty(), 1, 0, 5, "summary");
        TimeZone before = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"));
            repo.save(night);
            repo.record(run);
            SampleExclusion exclusion = repo.addExclusion(101, night.window(), "maintenance", night.window().start());

            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
            assertEquals(night.basic(), repo.basicFeatures(101, ALL));
            assertEquals(night.computed(), computed(101));
            assertEquals(night.window().end(), repo.watermark(101).orElseThrow());
            assertEquals(night.collectedAt(), repo.statusHistory(101, 1).get(0).collectedAt());
            assertEquals(List.of(run), repo.recentRuns(1));
            assertEquals(List.of(exclusion), repo.exclusions(List.of()));
            assertEquals(List.of("1"), select("SELECT COUNT(*) FROM dbo.basic_feature WHERE sample_time = '2025-03-30T02:30:00'"));
        } finally {
            TimeZone.setDefault(before);
        }
    }

    @Test
    void aFailedSaveLeavesNoTrace() throws Exception {
        repo.save(batch(101, T0, 1));
        // Make the last statement of the next transaction fail: the table it writes to is gone.
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE dbo.collection_watermark");
        }

        assertThrows(PersistenceException.class, () -> repo.save(batch(101, T0.plus(Duration.ofDays(1)), 1)));

        assertEquals(1, repo.basicFeatures(101, ALL).size(), "the new day's samples were rolled back");
        assertEquals(4, computed(101).size());
        assertEquals(1, repo.statusHistory(101, 10).size(), "the status snapshot was rolled back too");
    }

    // ─── Reads ───────────────────────────────────────────────────────────────────

    @Test
    void monitorSummariesShowHierarchyWatermarkLatestStatusAndCounts() {
        repo.save(batch(102, T0, 2));
        repo.save(batch(101, T0, 1));
        MonitorBatch latest = batch(101, T0.plus(Duration.ofDays(1)), 1);
        repo.save(latest);

        List<MonitorSummary> monitors = repo.monitors();

        assertEquals(List.of(101, 102), monitors.stream().map(MonitorSummary::monitorId).toList());
        MonitorSummary m = monitors.get(0);
        assertEquals("Motor M-01", m.machineName());
        assertEquals("Hall A", m.areaName());
        assertEquals(Optional.of(T0.plus(Duration.ofDays(2))), m.collectedUntil());
        assertEquals(new StatusSnapshot(latest.collectedAt(), latest.placement().monitor().status()), m.latestStatus().orElseThrow(),
            "latest of two snapshots; NULL stays null when read back");
        assertEquals(2, m.basicSamples());
        assertEquals(8, m.computedSamples());
    }

    @Test
    void emptyStoreHasNoMonitors() {
        assertTrue(repo.monitors().isEmpty());
        assertTrue(repo.recentRuns(5).isEmpty());
    }

    @Test
    void statusHistoryIsNewestFirstAndLimited() {
        for (int d = 0; d < 4; d++) {
            repo.save(batch(101, T0.plus(Duration.ofDays(d)), 1));
        }
        List<StatusSnapshot> history = repo.statusHistory(101, 3);
        assertEquals(3, history.size());
        assertEquals(batch(101, T0.plus(Duration.ofDays(3)), 1).collectedAt(), history.get(0).collectedAt());
        assertTrue(history.get(0).collectedAt().isAfter(history.get(1).collectedAt()));
    }

    @Test
    void datasetQuerySelectsColumnsInRequestedOrderAndFiltersTheWindow() {
        repo.save(batch(101, T0, 3));
        repo.save(batch(102, T0, 3));
        TimeWindow day2 = new TimeWindow(T0.plus(Duration.ofDays(1)), T0.plus(Duration.ofDays(2)));
        DatasetQuery q = new DatasetQuery(List.of(102, 101), day2,
            List.of(ComputedFeature.RPM, ComputedFeature.TA, ComputedFeature.KURTACCLX), OptionalInt.empty());

        List<DatasetRow> rows = new ArrayList<>();
        long n = repo.query(q, rows::add);

        assertEquals(8, n);
        assertEquals(8, rows.size());
        assertEquals(101, rows.get(0).monitorId(), "ordered by monitor, then time");
        assertEquals(102, rows.get(7).monitorId());
        assertTrue(rows.stream().allMatch(r -> day2.contains(r.time())));
        DatasetRow first = rows.get(0);
        assertEquals(1481.0, first.value(0).orElseThrow(), "RPM of day index 1");
        assertTrue(first.value(1).isEmpty(), "TA was never reported");
        assertEquals(3.0, first.value(2).orElseThrow());
    }

    @Test
    void datasetQueryHonoursTheLimit() {
        repo.save(batch(101, T0, 10));
        List<DatasetRow> rows = new ArrayList<>();
        assertEquals(5, repo.query(DatasetQuery.allFeatures(List.of(101), ALL).withLimit(5), rows::add));
        assertEquals(T0, rows.get(0).time());
        assertEquals(29, rows.get(0).values().size());
    }

    // ─── Run history ─────────────────────────────────────────────────────────────

    @Test
    void runHistoryIsNewestFirst() {
        repo.record(new RunRecord("a", T0, Duration.ofMillis(1200), "SUCCESS", Optional.empty(), 3, 0, 15, "summary a"));
        repo.record(new RunRecord("b", T0.plus(Duration.ofDays(1)), Duration.ofMillis(800), "PARTIAL",
            Optional.of("Ω".repeat(3000)), 3, 1, 5, "summary b Ω"));

        List<RunRecord> runs = repo.recentRuns(10);
        assertEquals(List.of("b", "a"), runs.stream().map(RunRecord::runId).toList());
        assertEquals(Duration.ofMillis(800), runs.get(0).elapsed());
        assertEquals("Ω".repeat(2000), runs.get(0).failure().orElseThrow(), "long failures are truncated");
        assertEquals("summary b Ω", runs.get(0).summary());
        assertEquals(1, repo.recentRuns(1).size());
    }

    // ─── Manual exclusions ───────────────────────────────────────────────────────

    @Test
    void exclusionsAreStoredListedAndRemoved() {
        repo.save(batch(101, T0, 3));
        repo.save(batch(102, T0, 3));
        TimeWindow day2 = new TimeWindow(T0.plus(Duration.ofDays(1)), T0.plus(Duration.ofDays(2)));

        SampleExclusion a = repo.addExclusion(101, day2, "  bearing replaced  ", T0);
        SampleExclusion b = repo.addExclusion(102, new TimeWindow(T0, T0.plusSeconds(3600)), "cable has 40 Ω", T0);

        assertTrue(a.id() > 0 && b.id() > a.id());
        assertEquals("bearing replaced", a.reason(), "reasons are trimmed");
        assertEquals(List.of(a, b), repo.exclusions(List.of()));
        assertEquals(List.of(b), repo.exclusions(List.of(102)));
        assertTrue(repo.removeExclusion(a.id()));
        assertFalse(repo.removeExclusion(a.id()));
        assertEquals(List.of(b), repo.exclusions(List.of()));
    }

    @Test
    void exclusionsNeedAReasonAndAKnownMonitor() {
        repo.save(batch(101, T0, 1));
        TimeWindow w = new TimeWindow(T0, T0.plusSeconds(60));
        assertThrows(IllegalArgumentException.class, () -> repo.addExclusion(101, w, "   ", T0));
        assertThrows(IllegalArgumentException.class, () -> repo.addExclusion(101, w, "x".repeat(501), T0));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class, () -> repo.addExclusion(999, w, "why", T0));
        assertTrue(unknown.getMessage().contains("999"));
    }

    @Test
    void datasetPipelineRunsAgainstTheRealDatabase() {
        repo.save(batch(101, T0, 3));
        SampleExclusion firstDay = repo.addExclusion(101, new TimeWindow(T0, T0.plus(Duration.ofDays(1))), "warm-up", T0);
        DatasetSpec spec = new DatasetSpec(List.of(101), Optional.empty(), Optional.empty(),
            List.of(ComputedFeature.RPM), List.of(), false, Sampling.DAILY, Optional.empty(), true);

        List<DatasetRow> rows = new ArrayList<>();
        DatasetPipeline.Stats stats = DatasetPipeline.run(repo, spec, repo.exclusions(List.of(101)), rows::add);

        assertEquals(12, stats.read());
        assertEquals(4, stats.excludedManually());
        assertEquals(List.of(1481.0, 1482.0), rows.stream().map(r -> r.values().get(0)).toList(), "daily mean of each remaining day");
        assertEquals(firstDay.window().end(), rows.get(0).time());
    }

    // ─── helpers ─────────────────────────────────────────────────────────────────

    List<ComputedFeatureSample> computed(int monitorId) {
        return computed(repo, monitorId);
    }

    static List<ComputedFeatureSample> computed(JdbcMotorDataRepository from, int monitorId) {
        List<ComputedFeatureSample> out = new ArrayList<>();
        from.query(DatasetQuery.allFeatures(List.of(monitorId), ALL), row -> {
            Map<ComputedFeature, Double> v = new EnumMap<>(ComputedFeature.class);
            ComputedFeature[] f = ComputedFeature.values();
            for (int i = 0; i < f.length; i++) {
                v.put(f[i], row.values().get(i));
            }
            out.add(new ComputedFeatureSample(row.time(), v));
        });
        return out;
    }

    /** @return the rows of a query on the repository's database, with a space between the columns */
    List<String> select(String sql) throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                StringJoiner row = new StringJoiner(" ");
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    row.add(rs.getString(i));
                }
                rows.add(row.toString());
            }
            return rows;
        }
    }

    /** A connection to the repository's own database, reached through its connection factory. */
    private Connection connect() throws Exception {
        java.lang.reflect.Field f = JdbcMotorDataRepository.class.getDeclaredField("connections");
        f.setAccessible(true);
        return ((JdbcMotorDataRepository.ConnectionFactory) f.get(repo)).open();
    }
}
