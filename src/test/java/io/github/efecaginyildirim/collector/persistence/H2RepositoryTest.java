package io.github.efecaginyildirim.collector.persistence;

import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.MonitorSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.github.efecaginyildirim.collector.persistence.Batches.T0;
import static io.github.efecaginyildirim.collector.persistence.Batches.batch;
import static org.junit.jupiter.api.Assertions.*;

/** The repository on H2, the database of the desktop app, with its files and URLs. */
class H2RepositoryTest extends AbstractRepositoryTest {

    @Override
    JdbcMotorDataRepository create() {
        return H2Database.inMemory();
    }

    @Test
    void fileDatabaseSurvivesARestart(@TempDir Path dir) {
        Path file = dir.resolve("nested/collector");
        try (JdbcMotorDataRepository first = H2Database.file(file)) {
            first.save(batch(101, T0, 2));
        }
        assertTrue(Files.exists(dir.resolve("nested/collector.mv.db")));
        try (JdbcMotorDataRepository second = H2Database.file(file)) {
            assertEquals(T0.plus(Duration.ofDays(2)), second.watermark(101).orElseThrow());
            assertEquals(2, second.basicFeatures(101, ALL).size());
        }
    }

    /** Version 2.0.2 wrote this file, with H2 2.3.232. Users have files like it, so a new H2 has to read it as it is. */
    @Test
    void aFileFromAnEarlierVersionCanBeReadAndExtended(@TempDir Path dir) throws IOException {
        try (InputStream file = getClass().getResourceAsStream("/db/version-2.0.2.mv.db")) {
            Files.copy(file, dir.resolve("collector.mv.db"));
        }
        repo.save(batch(101, T0, 3));

        try (JdbcMotorDataRepository old = H2Database.file(dir.resolve("collector"))) {
            assertEquals(List.of(101, 102), old.monitors().stream().map(MonitorSummary::monitorId).toList());
            assertEquals(repo.basicFeatures(101, ALL), old.basicFeatures(101, ALL));
            assertEquals(computed(repo, 101), computed(old, 101));
            assertEquals("run-1", old.recentRuns(1).get(0).runId());
            assertEquals("bearing replaced", old.exclusions(List.of(101)).get(0).reason());

            old.save(batch(101, T0.plus(Duration.ofDays(3)), 2));
            assertEquals(T0.plus(Duration.ofDays(5)), old.watermark(101).orElseThrow());
        }
    }

    /** If it had to sort by the monitor as well, H2 would forget the time range and read all rows of the monitor. */
    @Test
    void aDatasetQueryReadsNothingOutsideItsTimeRange() throws SQLException {
        String url = H2Database.withSettings("jdbc:h2:mem:plan");
        try (JdbcMotorDataRepository store = H2Database.open(url, "sa", "")) {
            store.initialize();
            store.save(batch(101, T0, 10));
            try (Connection c = DriverManager.getConnection(url, "sa", "");
                 PreparedStatement ps = c.prepareStatement("EXPLAIN ANALYZE " + JdbcMotorDataRepository.datasetSql(List.of(ComputedFeature.RPM)))) {
                ps.setInt(1, 101);
                ps.setObject(2, LocalDateTime.ofInstant(T0.plus(Duration.ofDays(5)), ZoneOffset.UTC));
                ps.setObject(3, LocalDateTime.ofInstant(T0.plus(Duration.ofDays(6)), ZoneOffset.UTC));
                try (ResultSet plan = ps.executeQuery()) {
                    assertTrue(plan.next());
                    Matcher rowsRead = Pattern.compile("scanCount: (\\d+)").matcher(plan.getString(1));
                    assertTrue(rowsRead.find());
                    assertTrue(Integer.parseInt(rowsRead.group(1)) < 10, "4 of 40 rows are in the range: " + plan.getString(1));
                }
            }
        }
    }

    @Test
    void configuredH2UrlsAreCompletedAndDialectsDetected() {
        assertEquals("jdbc:h2:file:./x;MODE=MSSQLServer;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            H2Database.withSettings("jdbc:h2:file:./x"));
        assertEquals("jdbc:h2:mem:a;db_close_delay=0;MODE=MSSQLServer;DATABASE_TO_LOWER=TRUE",
            H2Database.withSettings("jdbc:h2:mem:a;db_close_delay=0"), "explicit settings win");
        assertEquals(SqlDialect.SQL_SERVER, SqlDialect.fromJdbcUrl("jdbc:sqlserver://h:1433;databaseName=x"));
        assertEquals(SqlDialect.H2, SqlDialect.fromJdbcUrl("JDBC:H2:mem:x"));
        assertThrows(IllegalArgumentException.class, () -> SqlDialect.fromJdbcUrl("jdbc:postgresql://h/x"));
    }
}
