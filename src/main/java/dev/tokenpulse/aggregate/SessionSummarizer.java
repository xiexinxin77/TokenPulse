package dev.tokenpulse.aggregate;

import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;

@Component
public class SessionSummarizer {

    public record SessionKey(String module, String sessionId) {
    }

    /**
     * Recomputes {@code session_summary} for affected (module, session_id) pairs inside an active transaction.
     */
    public void recomputeSessionsInTx(Connection writeConn, Set<SessionKey> dirtySessions) throws SQLException {
        if (dirtySessions == null || dirtySessions.isEmpty()) {
            return;
        }
        try (Statement stmt = writeConn.createStatement()) {
            stmt.execute("""
                    CREATE TEMP TABLE IF NOT EXISTS _tmp_dirty_sessions (
                        module     VARCHAR,
                        session_id VARCHAR,
                        PRIMARY KEY (module, session_id)
                    )
                    """);
            stmt.execute("DELETE FROM _tmp_dirty_sessions");
        }
        try (PreparedStatement ps = writeConn.prepareStatement(
                "INSERT INTO _tmp_dirty_sessions (module, session_id) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
            for (SessionKey key : dirtySessions) {
                ps.setString(1, key.module());
                ps.setString(2, key.sessionId());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (Statement stmt = writeConn.createStatement()) {
            stmt.execute("""
                    DELETE FROM session_summary
                    USING _tmp_dirty_sessions d
                    WHERE session_summary.module = d.module
                      AND session_summary.session_id = d.session_id
                    """);
            stmt.execute("""
                    INSERT INTO session_summary (
                        module, session_id, project, first_ts, last_ts,
                        requests, total_tokens, cost_usd, models
                    )
                    SELECT
                        u.module,
                        u.session_id,
                        MAX(u.project) AS project,
                        MIN(u.ts) AS first_ts,
                        MAX(u.ts) AS last_ts,
                        COUNT(*) AS requests,
                        SUM(u.input_uncached + u.cache_read + u.cache_write + u.output) AS total_tokens,
                        SUM(COALESCE(u.cost_usd, 0)) AS cost_usd,
                        list(DISTINCT u.model ORDER BY u.model) AS models
                    FROM usage_event u
                    JOIN _tmp_dirty_sessions d
                      ON u.module = d.module AND u.session_id = d.session_id
                    GROUP BY u.module, u.session_id
                    """);
        }
    }

    /**
     * Rebuilds the entire {@code session_summary} table from {@code usage_event} inside an active transaction.
     */
    public void rebuildAllInTx(Connection writeConn) throws SQLException {
        try (Statement stmt = writeConn.createStatement()) {
            stmt.execute("DELETE FROM session_summary");
            stmt.execute("""
                    INSERT INTO session_summary (
                        module, session_id, project, first_ts, last_ts,
                        requests, total_tokens, cost_usd, models
                    )
                    SELECT
                        module,
                        session_id,
                        MAX(project) AS project,
                        MIN(ts) AS first_ts,
                        MAX(ts) AS last_ts,
                        COUNT(*) AS requests,
                        SUM(input_uncached + cache_read + cache_write + output) AS total_tokens,
                        SUM(COALESCE(cost_usd, 0)) AS cost_usd,
                        list(DISTINCT model ORDER BY model) AS models
                    FROM usage_event
                    GROUP BY module, session_id
                    """);
        }
    }
}
