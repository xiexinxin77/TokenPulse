package dev.tokenpulse.ingest;

import com.github.luben.zstd.Zstd;
import dev.tokenpulse.store.DuckDbConfig;
import dev.tokenpulse.store.SourceFileRepository;
import dev.tokenpulse.store.SourceFileState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "tokenpulse.single-instance-lock=false",
        "ingest.enabled=false"
})
class MultiSourceIngestTest {

    @TempDir
    static Path tempRoot;

    static Path dataDir;
    static Path codexSessionsDir;
    static Path codexArchivedDir;
    static Path antigravityBrainDir;
    static Path ccSwitchDbPath;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws Exception {
        dataDir = tempRoot.resolve("data");
        codexSessionsDir = tempRoot.resolve("codex-sessions");
        codexArchivedDir = tempRoot.resolve("codex-archived");
        antigravityBrainDir = tempRoot.resolve("agy-brain");
        ccSwitchDbPath = tempRoot.resolve("cc-switch.db");

        Files.createDirectories(dataDir);
        Files.createDirectories(codexSessionsDir);
        Files.createDirectories(codexArchivedDir);
        Files.createDirectories(antigravityBrainDir);

        registry.add("tokenpulse.data-dir", () -> dataDir.toAbsolutePath().toString());
        registry.add("sources.claude-code.enabled", () -> "false");
        registry.add("sources.codex.enabled", () -> "true");
        registry.add("sources.codex.roots[0]", () -> codexSessionsDir.toAbsolutePath().toString());
        registry.add("sources.codex.roots[1]", () -> codexArchivedDir.toAbsolutePath().toString());
        registry.add("sources.antigravity.enabled", () -> "true");
        registry.add("sources.antigravity.roots[0]", () -> antigravityBrainDir.toAbsolutePath().toString());
        registry.add("sources.claude-desktop.enabled", () -> "true");
        registry.add("sources.claude-desktop.db", () -> ccSwitchDbPath.toAbsolutePath().toString());
    }

    @Autowired
    private DuckDbConfig duckDb;

    @Autowired
    private SourceFileRepository sourceFileRepository;

    @Autowired
    private FileIngestRunner ingestRunner;

    @Autowired
    private ReconcileScanner reconcileScanner;

    @Autowired
    private PollingScheduler pollingScheduler;

    @BeforeEach
    void resetAll() throws Exception {
        ingestRunner.awaitIdleAndFlush();
        ingestRunner.clearCache();
        pollingScheduler.clearCache();
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("DELETE FROM usage_event");
                stmt.execute("DELETE FROM parse_error");
                stmt.execute("DELETE FROM source_file");
            }
        }
        cleanChildren(codexSessionsDir);
        cleanChildren(codexArchivedDir);
        cleanChildren(antigravityBrainDir);
        Files.deleteIfExists(ccSwitchDbPath);
    }

    @Test
    void codexZstArchiveDeduplicatesCleanlyWithLiveSessionFile() throws Exception {
        byte[] golden = getClass().getResourceAsStream("/fixtures/codex-golden.jsonl").readAllBytes();
        Path liveFile = codexSessionsDir.resolve("ses_codex_01.jsonl");
        Files.write(liveFile, golden);

        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        assertThat(queryLong("SELECT COUNT(*) FROM usage_event WHERE module = 'codex'")).isEqualTo(3L);
        assertThat(queryLong("SELECT SUM(input_uncached) FROM usage_event WHERE module = 'codex'"))
                .isEqualTo(8_073L + 276L + 656L);
        assertThat(queryLong("SELECT SUM(cache_read) FROM usage_event WHERE module = 'codex'"))
                .isEqualTo(20_096L + 28_032L + 32_896L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event WHERE module = 'codex'"))
                .isEqualTo(11L + 108L + 133L);

        // Archive the exact same session as .jsonl.zst and remove live file
        Path zstFile = codexArchivedDir.resolve("ses_codex_01.jsonl.zst");
        Files.write(zstFile, Zstd.compress(golden));
        Files.delete(liveFile);

        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        // Totals remain strictly identical; archive file marked done with decompressed byte offset
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event WHERE module = 'codex'")).isEqualTo(3L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event WHERE module = 'codex'")).isEqualTo(252L);

        SourceFileState zstState = sourceFileRepository.findByPath(zstFile.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(zstState.kind()).isEqualTo("zst");
        assertThat(zstState.status()).isEqualTo("done");
        assertThat(zstState.byteOffset()).isEqualTo(golden.length);
    }

    @Test
    void antigravityIngestsTranscriptAndIgnoresTranscriptFull() throws Exception {
        Path logsDir = Files.createDirectories(antigravityBrainDir.resolve("conv-uuid-99/.system_generated/logs"));
        byte[] golden = getClass().getResourceAsStream("/fixtures/antigravity-golden.jsonl").readAllBytes();
        Files.write(logsDir.resolve("transcript.jsonl"), golden);

        // Write a transcript_full.jsonl with a distinct step_index that must NEVER be ingested
        String fullExtra = """
                {"step_index":999,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"2026-12-09T04:01:00Z","model":"gemini-4-neon-xhigh","input_tokens":999999,"cache_read_tokens":0,"output_tokens":999999}
                """;
        Files.writeString(logsDir.resolve("transcript_full.jsonl"), fullExtra, StandardCharsets.UTF_8);

        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        assertThat(queryLong("SELECT COUNT(*) FROM usage_event WHERE module = 'antigravity'")).isEqualTo(3L);
        assertThat(queryLong("SELECT SUM(input_uncached) FROM usage_event WHERE module = 'antigravity'"))
                .isEqualTo(24_884L + 5_236L + 2_096L);
        assertThat(queryLong("SELECT SUM(cache_read) FROM usage_event WHERE module = 'antigravity'"))
                .isEqualTo(24_492L + 29_651L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event WHERE module = 'antigravity'"))
                .isEqualTo(4_766L + 1_940L + 495L);
    }

    @Test
    void ccSwitchReadsOnlyProxyClaudeDesktopRowsNeverTouchesProvidersAndHandlesLookback() throws Exception {
        // 1. Missing DB is handled gracefully
        pollingScheduler.pollAllNow();
        SourceFileState missingState = sourceFileRepository.findByPath(ccSwitchDbPath.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(missingState.status()).isEqualTo("missing");

        // 2. Create SQLite DB with mixed data_source rows + a poison providers view that errors if ever queried!
        try (Connection sqlite = DriverManager.getConnection("jdbc:sqlite:" + ccSwitchDbPath.toAbsolutePath());
             Statement stmt = sqlite.createStatement()) {
            stmt.execute("""
                    CREATE TABLE proxy_request_logs (
                        request_id TEXT PRIMARY KEY,
                        provider_id TEXT,
                        app_type TEXT,
                        model TEXT,
                        request_model TEXT,
                        input_tokens INTEGER,
                        output_tokens INTEGER,
                        cache_read_tokens INTEGER,
                        cache_creation_tokens INTEGER,
                        total_cost_usd TEXT,
                        latency_ms INTEGER,
                        first_token_ms INTEGER,
                        status_code INTEGER,
                        session_id TEXT,
                        created_at INTEGER,
                        data_source TEXT,
                        input_token_semantics INTEGER
                    )
                    """);
            // Poison view: if any query ever touches `providers` or `settings`, SQLite immediately throws.
            stmt.execute("CREATE VIEW providers AS SELECT * FROM non_existent_secret_table");
            stmt.execute("CREATE VIEW settings AS SELECT * FROM non_existent_secret_table");

            // Golden proxy row (Section 4): 1540 / 168192 / 0 / 10, cost $0.04592992
            stmt.execute("""
                    INSERT INTO proxy_request_logs VALUES (
                        'req_proxy_golden', 'p1', 'claude-desktop', 'claude-sonnet-4-6', 'claude-sonnet-4-6',
                        1540, 10, 168192, 0, '0.04592992', 820, 210, 200, 'ses_ccs_1', 1796800000, 'proxy', 2
                    )
                    """);
            // Non-claude-desktop proxy row -> skipped & counted
            stmt.execute("""
                    INSERT INTO proxy_request_logs VALUES (
                        'req_proxy_cc_dup', 'p1', 'claude-code', 'claude-sonnet-4-6', 'claude-sonnet-4-6',
                        500, 50, 0, 0, '0.01', 300, 100, 200, 'ses_dup', 1796800010, 'proxy', 2
                    )
                    """);
            // Historical copy rows from other data_sources -> MUST NOT be read
            stmt.execute("""
                    INSERT INTO proxy_request_logs VALUES
                        ('req_copy_1', 'p1', 'claude', 'claude-opus-5-5', 'claude-opus-5-5', 999, 99, 0, 0, '1.0', NULL, NULL, 200, 's1', 1796800020, 'session_log', 0),
                        ('req_copy_2', 'p1', 'codex', 'gpt-6.2-sol', 'gpt-6.2-sol', 999, 99, 0, 0, '1.0', NULL, NULL, 200, 's2', 1796800021, 'codex_session', 1),
                        ('req_copy_3', 'p1', 'agy', 'gemini-4-pro', 'gemini-4-pro', 999, 99, 0, 0, '1.0', NULL, NULL, 200, 's3', 1796800022, 'agy_session', 2)
                    """);
        }

        pollingScheduler.pollAllNow();

        assertThat(queryLong("SELECT COUNT(*) FROM usage_event WHERE module = 'claude-desktop'")).isEqualTo(1L);
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT event_id, input_uncached, cache_read, cache_write, output,
                            cost_usd, cost_source, latency_ms, status_code
                     FROM usage_event WHERE module = 'claude-desktop'
                     """)) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("ccs:req_proxy_golden");
            assertThat(rs.getLong(2)).isEqualTo(1_540L);
            assertThat(rs.getLong(3)).isEqualTo(168_192L);
            assertThat(rs.getLong(4)).isEqualTo(0L);
            assertThat(rs.getLong(5)).isEqualTo(10L);
            assertThat(rs.getBigDecimal(6)).isEqualByComparingTo(new BigDecimal("0.04592992"));
            assertThat(rs.getString(7)).isEqualTo("proxy");
            assertThat(rs.getInt(8)).isEqualTo(820);
            assertThat(rs.getInt(9)).isEqualTo(200);
        }

        SourceFileState activeState = sourceFileRepository.findByPath(ccSwitchDbPath.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(activeState.status()).isEqualTo("active");
        assertThat(activeState.skipped()).isEqualTo(1L); // the claude-code proxy row

        // 3. Late-arriving row within the 10-minute lookback window (watermark - 300s) is still captured!
        try (Connection sqlite = DriverManager.getConnection("jdbc:sqlite:" + ccSwitchDbPath.toAbsolutePath());
             Statement stmt = sqlite.createStatement()) {
            stmt.execute("""
                    INSERT INTO proxy_request_logs VALUES (
                        'req_proxy_late', 'p1', 'claude-desktop', 'claude-haiku-5-5', 'claude-haiku-5-5',
                        300, 40, 1000, 0, '0.0025', 450, 90, 200, 'ses_ccs_2', 1796799710, 'proxy', 2
                    )
                    """);
        }

        pollingScheduler.pollAllNow();
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event WHERE module = 'claude-desktop'")).isEqualTo(2L);
    }

    private long queryLong(String sql) throws Exception {
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void cleanChildren(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (var stream = Files.list(dir)) {
            for (Path child : stream.toList()) {
                deleteRecursively(child);
            }
        }
    }

    private static void deleteRecursively(Path path) throws Exception {
        if (Files.isDirectory(path)) {
            try (var stream = Files.list(path)) {
                for (Path child : stream.toList()) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }
}
