package io.github.efecaginyildirim.collector.persistence;

import io.github.efecaginyildirim.collector.config.AppConfig.DatabaseConfig;
import io.github.efecaginyildirim.collector.model.BasicFeature;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.model.ComputedFeatureSample;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.github.efecaginyildirim.collector.model.ComputedFeature.*;
import static io.github.efecaginyildirim.collector.persistence.Batches.T0;
import static io.github.efecaginyildirim.collector.persistence.Batches.batch;
import static io.github.efecaginyildirim.collector.persistence.Batches.placement;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The repository on a real SQL Server, the one in docker-compose.yml. Every test has a database of its own.
 * <pre>
 * docker compose up --detach --wait db
 * mvn test -Dtest='SqlServer*IT'
 * </pre>
 */
class SqlServerRepositoryIT extends AbstractRepositoryTest {

    private static final String SERVER = "jdbc:sqlserver://localhost:1433;encrypt=true;trustServerCertificate=true";
    private static final String USER = "sa";
    private static final String PASSWORD = "Local-Dev-Only-1!";

    private final String database = "test_" + System.nanoTime();

    /** @return what the example configuration adds to the URL */
    String options() {
        return ";useBulkCopyForBatchInsert=true";
    }

    @Override
    JdbcMotorDataRepository create() throws SQLException {
        onServer("CREATE DATABASE " + database);
        JdbcMotorDataRepository created = JdbcMotorDataRepository.create(
            new DatabaseConfig(SERVER + ";databaseName=" + database + options(), USER, PASSWORD));
        created.initialize();
        return created;
    }

    @AfterEach
    void drop() throws SQLException {
        onServer("ALTER DATABASE " + database + " SET SINGLE_USER WITH ROLLBACK IMMEDIATE");
        onServer("DROP DATABASE " + database);
    }

    @Test
    void theDailyViewHasOneRowPerMonitorAndDay() throws Exception {
        repo.save(batch(101, T0, 2));
        MonitorBatch b = batch(102, T0, 1);
        repo.save(new MonitorBatch(b.placement(), b.collectedAt(), b.window(), List.of(), b.computed())); // no aggregate of that day

        assertEquals(List.of(
            "101 2025-05-01 4 1480.0 {\"velocityX\":0}",
            "101 2025-05-02 4 1481.0 {\"velocityX\":1}",
            "102 2025-05-01 4 1480.0 null"),
            select("SELECT monitor_id, day, samples, avg_rpm, json_avg FROM dbo.v_monitor_daily ORDER BY monitor_id, day"));
    }

    @Test
    void theDailyViewAveragesTheSamplesOfADay() throws Exception {
        Map<ComputedFeature, Double> low = new EnumMap<>(ComputedFeature.class);
        Map<ComputedFeature, Double> high = new EnumMap<>(ComputedFeature.class);
        for (ComputedFeature f : ComputedFeature.values()) {
            low.put(f, 0.0);
            high.put(f, 2.0 * f.ordinal()); // the average is the position of the feature
        }
        TimeWindow day = new TimeWindow(T0, T0.plus(Duration.ofDays(1)));
        repo.save(new MonitorBatch(placement(101), day.end(), day, List.of(new BasicFeature(T0, "bf", "avg", "min", "max")),
            List.of(new ComputedFeatureSample(T0, low), new ComputedFeatureSample(T0.plusSeconds(60), high))));

        String averages = Stream.of(VRMSX, VRMSY, VRMSZ, KURTACCLX, BPFO, RPM, LOAD, TA)
            .map(f -> String.valueOf((double) f.ordinal())).collect(Collectors.joining(" "));
        assertEquals(List.of("101 Motor M-01 Bearing DE 2025-05-01 avg min max 2 " + averages), select("SELECT * FROM dbo.v_monitor_daily"));
    }

    private static void onServer(String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(SERVER, USER, PASSWORD); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}
