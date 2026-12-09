package dev.tokenpulse.aggregate;

import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Set;

@Component
public class HourlyAggregator {

    /**
     * Recomputes {@code agg_hourly} for the given UTC hour buckets by deleting and re-aggregating
     * from {@code usage_event} inside the caller's active transaction (Section 7).
     */
    public void recomputeHoursInTx(Connection writeConn, Set<LocalDateTime> dirtyUtcHours) throws SQLException {
        if (dirtyUtcHours == null || dirtyUtcHours.isEmpty()) {
            return;
        }
        try (Statement stmt = writeConn.createStatement()) {
            stmt.execute("CREATE TEMP TABLE IF NOT EXISTS _tmp_dirty_hours (hour TIMESTAMP PRIMARY KEY)");
            stmt.execute("DELETE FROM _tmp_dirty_hours");
        }
        try (PreparedStatement ps = writeConn.prepareStatement(
                "INSERT INTO _tmp_dirty_hours (hour) VALUES (?) ON CONFLICT DO NOTHING")) {
            for (LocalDateTime h : dirtyUtcHours) {
                ps.setObject(1, h);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (Statement stmt = writeConn.createStatement()) {
            stmt.execute("DELETE FROM agg_hourly WHERE hour IN (SELECT hour FROM _tmp_dirty_hours)");
            stmt.execute("""
                    INSERT INTO agg_hourly (
                        hour, module, model, project,
                        requests, input_uncached, cache_read, cache_write,
                        output, thinking, cost_usd, unpriced_requests
                    )
                    SELECT
                        date_trunc('hour', ts) AS hour,
                        module,
                        model,
                        COALESCE(project, '') AS project,
                        COUNT(*) AS requests,
                        SUM(input_uncached) AS input_uncached,
                        SUM(cache_read) AS cache_read,
                        SUM(cache_write) AS cache_write,
                        SUM(output) AS output,
                        SUM(COALESCE(thinking, 0)) AS thinking,
                        SUM(COALESCE(cost_usd, 0)) AS cost_usd,
                        SUM(CASE WHEN cost_source = 'unpriced' THEN 1 ELSE 0 END) AS unpriced_requests
                    FROM usage_event
                    WHERE date_trunc('hour', ts) IN (SELECT hour FROM _tmp_dirty_hours)
                    GROUP BY 1, 2, 3, 4
                    """);
        }
    }

    /**
     * Rebuilds the entire {@code agg_hourly} table from {@code usage_event} inside an active transaction.
     */
    public void rebuildAllInTx(Connection writeConn) throws SQLException {
        try (Statement stmt = writeConn.createStatement()) {
            stmt.execute("DELETE FROM agg_hourly");
            stmt.execute("""
                    INSERT INTO agg_hourly (
                        hour, module, model, project,
                        requests, input_uncached, cache_read, cache_write,
                        output, thinking, cost_usd, unpriced_requests
                    )
                    SELECT
                        date_trunc('hour', ts) AS hour,
                        module,
                        model,
                        COALESCE(project, '') AS project,
                        COUNT(*) AS requests,
                        SUM(input_uncached) AS input_uncached,
                        SUM(cache_read) AS cache_read,
                        SUM(cache_write) AS cache_write,
                        SUM(output) AS output,
                        SUM(COALESCE(thinking, 0)) AS thinking,
                        SUM(COALESCE(cost_usd, 0)) AS cost_usd,
                        SUM(CASE WHEN cost_source = 'unpriced' THEN 1 ELSE 0 END) AS unpriced_requests
                    FROM usage_event
                    GROUP BY 1, 2, 3, 4
                    """);
        }
    }
}
