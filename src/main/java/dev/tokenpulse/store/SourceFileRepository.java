package dev.tokenpulse.store;

import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

@Repository
public class SourceFileRepository {

    public static final int MAX_ERROR_SAMPLES_PER_FILE = 100;

    private final DuckDbConfig duckDb;
    private final AtomicInteger nextFileId = new AtomicInteger(0);

    public SourceFileRepository(DuckDbConfig duckDb, SchemaMigrator schemaMigrator) throws SQLException {
        this.duckDb = duckDb;
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COALESCE(MAX(file_id), 0) FROM source_file")) {
            if (rs.next()) {
                nextFileId.set(rs.getInt(1));
            }
        }
    }

    public int allocateFileId() {
        return nextFileId.incrementAndGet();
    }

    public Optional<SourceFileState> findByPath(String path) throws SQLException {
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT file_id, module, path, kind, file_key, size, mtime,
                            byte_offset, line_no, CAST(parser_state AS VARCHAR),
                            status, events, skipped, parse_errors, last_ingested
                     FROM source_file
                     WHERE path = ?
                     """)) {
            ps.setString(1, path);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public List<SourceFileState> findByModule(String module) throws SQLException {
        List<SourceFileState> list = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT file_id, module, path, kind, file_key, size, mtime,
                            byte_offset, line_no, CAST(parser_state AS VARCHAR),
                            status, events, skipped, parse_errors, last_ingested
                     FROM source_file
                     WHERE module = ?
                     """)) {
            ps.setString(1, module);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        }
        return list;
    }

    /**
     * Upserts a source_file checkpoint row inside an existing write transaction.
     */
    public void upsertInTx(Connection writeConn, SourceFileState state) throws SQLException {
        try (PreparedStatement ps = writeConn.prepareStatement("""
                INSERT INTO source_file (
                    file_id, module, path, kind, file_key, size, mtime,
                    byte_offset, line_no, parser_state, status,
                    events, skipped, parse_errors, last_ingested
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), ?, ?, ?, ?, ?)
                ON CONFLICT (file_id) DO UPDATE SET
                    module = EXCLUDED.module,
                    path = EXCLUDED.path,
                    kind = EXCLUDED.kind,
                    file_key = EXCLUDED.file_key,
                    size = EXCLUDED.size,
                    mtime = EXCLUDED.mtime,
                    byte_offset = EXCLUDED.byte_offset,
                    line_no = EXCLUDED.line_no,
                    parser_state = EXCLUDED.parser_state,
                    status = EXCLUDED.status,
                    events = EXCLUDED.events,
                    skipped = EXCLUDED.skipped,
                    parse_errors = EXCLUDED.parse_errors,
                    last_ingested = EXCLUDED.last_ingested
                """)) {
            ps.setInt(1, state.fileId());
            ps.setString(2, state.module());
            ps.setString(3, state.path());
            ps.setString(4, state.kind());
            ps.setString(5, state.fileKey());
            ps.setLong(6, state.size());
            setUtcTimestamp(ps, 7, state.mtime());
            ps.setLong(8, state.byteOffset());
            ps.setLong(9, state.lineNo());
            if (state.parserStateJson() == null) {
                ps.setNull(10, Types.VARCHAR);
            } else {
                ps.setString(10, state.parserStateJson());
            }
            ps.setString(11, state.status());
            ps.setLong(12, state.events());
            ps.setLong(13, state.skipped());
            ps.setLong(14, state.parseErrors());
            setUtcTimestamp(ps, 15, state.lastIngested());
            ps.executeUpdate();
        }
    }

    /**
     * Inserts parse error samples while keeping at most 100 sample rows per file_id.
     */
    public void insertParseErrorsInTx(Connection writeConn, int fileId, List<ParseErrorRecord> errors)
            throws SQLException {
        if (errors == null || errors.isEmpty()) {
            return;
        }
        int existing = 0;
        try (PreparedStatement countPs = writeConn.prepareStatement(
                "SELECT COUNT(*) FROM parse_error WHERE file_id = ?")) {
            countPs.setInt(1, fileId);
            try (ResultSet rs = countPs.executeQuery()) {
                if (rs.next()) {
                    existing = rs.getInt(1);
                }
            }
        }
        int remaining = MAX_ERROR_SAMPLES_PER_FILE - existing;
        if (remaining <= 0) {
            return;
        }
        int toInsert = Math.min(remaining, errors.size());
        try (PreparedStatement ps = writeConn.prepareStatement("""
                INSERT INTO parse_error (file_id, line_no, byte_offset, code, message, seen_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            for (int i = 0; i < toInsert; i++) {
                ParseErrorRecord err = errors.get(i);
                ps.setInt(1, err.fileId());
                ps.setLong(2, err.lineNo());
                ps.setLong(3, err.byteOffset());
                ps.setString(4, err.code());
                ps.setString(5, err.message());
                setUtcTimestamp(ps, 6, err.seenAt());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static SourceFileState mapRow(ResultSet rs) throws SQLException {
        return new SourceFileState(
                rs.getInt(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getLong(6),
                readUtcTimestamp(rs, 7),
                rs.getLong(8),
                rs.getLong(9),
                rs.getString(10),
                rs.getString(11),
                rs.getLong(12),
                rs.getLong(13),
                rs.getLong(14),
                readUtcTimestamp(rs, 15)
        );
    }

    static void setUtcTimestamp(PreparedStatement ps, int index, Instant instant) throws SQLException {
        if (instant == null) {
            ps.setNull(index, Types.TIMESTAMP);
        } else {
            ps.setObject(index, LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
        }
    }

    static Instant readUtcTimestamp(ResultSet rs, int index) throws SQLException {
        LocalDateTime ldt = rs.getObject(index, LocalDateTime.class);
        return ldt == null ? null : ldt.toInstant(ZoneOffset.UTC);
    }
}
