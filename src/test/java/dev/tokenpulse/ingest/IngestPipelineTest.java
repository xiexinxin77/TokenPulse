package dev.tokenpulse.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.source.ClaudeCodeAdapter;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "tokenpulse.single-instance-lock=false",
        "ingest.enabled=false",
        "ingest.debounce-millis=100",
        "ingest.tail-timeout-seconds=60"
})
class IngestPipelineTest {

    @TempDir
    static Path tempRoot;

    static Path dataDir;
    static Path claudeProjectsDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws Exception {
        dataDir = tempRoot.resolve("data");
        claudeProjectsDir = tempRoot.resolve("claude-projects");
        Files.createDirectories(dataDir);
        Files.createDirectories(claudeProjectsDir);
        registry.add("tokenpulse.data-dir", () -> dataDir.toAbsolutePath().toString());
        registry.add("sources.claude-code.enabled", () -> "true");
        registry.add("sources.claude-code.roots[0]", () -> claudeProjectsDir.toAbsolutePath().toString());
        registry.add("sources.codex.enabled", () -> "false");
        registry.add("sources.antigravity.enabled", () -> "false");
        registry.add("sources.claude-desktop.enabled", () -> "false");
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
    private ClaudeCodeAdapter claudeCodeAdapter;

    @Autowired
    private IngestWriter ingestWriter;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void resetDatabaseAndTempSources() throws Exception {
        ingestRunner.awaitIdleAndFlush();
        ingestRunner.clearCache();
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("DELETE FROM usage_event");
                stmt.execute("DELETE FROM parse_error");
                stmt.execute("DELETE FROM source_file");
            }
        }
        // Clean project subdirectories between tests
        try (var stream = Files.list(claudeProjectsDir)) {
            for (Path child : stream.toList()) {
                deleteRecursively(child);
            }
        }
    }

    @Test
    void goldenIngestIsIdempotentAcrossReimportsAndSessionContinuationCopies() throws Exception {
        Path projectDir = Files.createDirectories(claudeProjectsDir.resolve("-Users-dev-TokenPulse"));
        Path file1 = projectDir.resolve("ses_golden_01.jsonl");
        byte[] golden = getClass().getResourceAsStream("/fixtures/claude-code-golden.jsonl").readAllBytes();
        Files.write(file1, golden);

        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(2L);
        assertThat(queryLong("SELECT SUM(input_uncached) FROM usage_event")).isEqualTo(16L);
        assertThat(queryLong("SELECT SUM(cache_read) FROM usage_event")).isEqualTo(61_470L);
        assertThat(queryLong("SELECT SUM(cache_write) FROM usage_event")).isEqualTo(62_750L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event")).isEqualTo(1_406L);

        // Simulate session continuation copying the old turns into a brand new file
        Path file2 = projectDir.resolve("ses_golden_02.jsonl");
        Files.write(file2, golden);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        // Primary key cc:<requestId> keeps totals completely unchanged!
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(2L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event")).isEqualTo(1_406L);

        // Cross-batch conflict tie-breaking: smaller output must NOT overwrite, larger output MUST overwrite,
        // and equal output keeps later timestamp.
        Path file3 = projectDir.resolve("ses_conflict.jsonl");
        String smallerOut = makeEventLine("req_turn_a", "2026-12-09T09:00:00Z", 2, 100) + "\n";
        Files.writeString(file3, smallerOut, StandardCharsets.UTF_8);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        assertThat(queryLong("SELECT output FROM usage_event WHERE event_id = 'cc:req_turn_a'")).isEqualTo(894L);

        String largerOut = makeEventLine("req_turn_a", "2026-12-09T02:00:04Z", 2, 950) + "\n";
        Files.writeString(file3, largerOut, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        assertThat(queryLong("SELECT output FROM usage_event WHERE event_id = 'cc:req_turn_a'")).isEqualTo(950L);

        String sameOutLaterTs = makeEventLine("req_turn_a", "2026-12-09T02:00:09Z", 2, 950) + "\n";
        Files.writeString(file3, sameOutLaterTs, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        assertThat(queryString("SELECT CAST(ts AS VARCHAR) FROM usage_event WHERE event_id = 'cc:req_turn_a'"))
                .startsWith("2026-12-09 02:00:09");
    }

    @Test
    void handlesPartialLineWriteThenAppendWithoutDuplication() throws Exception {
        Path projectDir = Files.createDirectories(claudeProjectsDir.resolve("-Users-dev-Demo"));
        Path file = projectDir.resolve("partial.jsonl");

        String line1 = makeEventLine("req_p1", "2026-12-09T04:00:00Z", 10, 50) + "\n";
        String line2Full = makeEventLine("req_p2", "2026-12-09T04:00:05Z", 20, 80) + "\n";
        int split = line2Full.length() / 2;
        String line2Part1 = line2Full.substring(0, split);
        String line2Part2 = line2Full.substring(split);

        // 1. Write line1 + first half of line2 (no trailing newline)
        Files.writeString(file, line1 + line2Part1, StandardCharsets.UTF_8);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(1L);
        SourceFileState state1 = sourceFileRepository.findByPath(file.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(state1.byteOffset()).isEqualTo(line1.getBytes(StandardCharsets.UTF_8).length);

        // 2. Append remainder of line2 with newline
        Files.writeString(file, line2Part2, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(2L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event")).isEqualTo(130L);
        SourceFileState state2 = sourceFileRepository.findByPath(file.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(state2.byteOffset()).isEqualTo((line1 + line2Full).getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    void handlesTruncationReplacementDeletionAndCrashRecovery() throws Exception {
        Path projectDir = Files.createDirectories(claudeProjectsDir.resolve("-Users-dev-Ops"));
        Path file = projectDir.resolve("lifecycle.jsonl");

        // Initial write
        String l1 = makeEventLine("req_l1", "2026-12-09T05:00:00Z", 10, 100) + "\n";
        String l2 = makeEventLine("req_l2", "2026-12-09T05:00:05Z", 10, 200) + "\n";
        Files.writeString(file, l1 + l2, StandardCharsets.UTF_8);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(2L);

        // 1. Truncate (rewrite shorter file with a new event)
        String l3 = makeEventLine("req_l3", "2026-12-09T05:01:00Z", 15, 300) + "\n";
        Files.writeString(file, l3, StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(3L);

        // 2. Atomic replacement (new inode on same path, even if size >= previous byte_offset)
        Path staging = projectDir.resolve(".new_tmp");
        String l4 = makeEventLine("req_l4", "2026-12-09T05:02:00Z", 25, 400) + "\n";
        String l5 = makeEventLine("req_l5", "2026-12-09T05:02:05Z", 35, 500) + "\n";
        Files.writeString(staging, l4 + l5, StandardCharsets.UTF_8);
        Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(5L);

        // 3. Simulate crash before checkpoint commit (rollback byte_offset to 0 + clear in-memory cache)
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("UPDATE source_file SET byte_offset = 0, line_no = 0");
            }
        }
        ingestRunner.clearCache();
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        // Re-reading from 0 produces zero duplicates!
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(5L);
        assertThat(queryLong("SELECT SUM(output) FROM usage_event")).isEqualTo(1_500L);

        // 4. Delete file -> status becomes missing, ingested events preserved
        Files.delete(file);
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
        SourceFileState missing = sourceFileRepository.findByPath(file.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(missing.status()).isEqualTo("missing");
        assertThat(queryLong("SELECT COUNT(*) FROM usage_event")).isEqualTo(5L);
    }

    @Test
    void recordsTruncatedTailAfterTimeoutAndCapsErrorSamplesAt100() throws Exception {
        Path projectDir = Files.createDirectories(claudeProjectsDir.resolve("-Users-dev-Err"));
        Path file = projectDir.resolve("errors.jsonl");

        // 120 malformed JSON lines + 1 stalled incomplete trailing line
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 120; i++) {
            sb.append("not-json-line-").append(i).append('\n');
        }
        sb.append("{\"type\":\"assistant\",\"message\":{\"usage\":{\"broken\":"); // no newline
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);

        // Backdate mtime by 120s so the trailing partial line triggers the 60s truncated_tail rule
        Instant now = Instant.parse("2026-12-09T06:00:00Z");
        Files.setLastModifiedTime(file, FileTime.from(now.minusSeconds(120)));

        TailReader fixedClockReader = new TailReader(objectMapper, Clock.fixed(now, ZoneOffset.UTC), 60);
        ingestRunner.processFileNow(claudeCodeAdapter, file, fixedClockReader);
        ingestWriter.flush();

        SourceFileState state = sourceFileRepository.findByPath(file.toAbsolutePath().normalize().toString()).orElseThrow();
        // Exact total error count = 120 malformed + 1 truncated_tail = 121
        assertThat(state.parseErrors()).isEqualTo(121L);
        assertThat(state.byteOffset()).isEqualTo(Files.size(file));
        // Stored error samples capped strictly at 100 per file (Section 5)
        assertThat(queryLong("SELECT COUNT(*) FROM parse_error WHERE file_id = " + state.fileId())).isEqualTo(100L);

        // Test truncated_tail specifically on a clean file
        Path tailFile = projectDir.resolve("stalled_tail.jsonl");
        Files.writeString(tailFile, "{\"type\":\"assistant\",\"message\":{\"usage\":{", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(tailFile, FileTime.from(now.minusSeconds(90)));
        ingestRunner.processFileNow(claudeCodeAdapter, tailFile, fixedClockReader);
        ingestWriter.flush();

        SourceFileState tailState = sourceFileRepository.findByPath(tailFile.toAbsolutePath().normalize().toString()).orElseThrow();
        assertThat(tailState.parseErrors()).isEqualTo(1L);
        assertThat(queryString("SELECT code FROM parse_error WHERE file_id = " + tailState.fileId()))
                .isEqualTo("truncated_tail");
    }

    @Test
    void macOsFileWatcherIngestsAppendedEventWithinTwoSeconds() throws Exception {
        Path projectDir = Files.createDirectories(claudeProjectsDir.resolve("-Users-dev-Live"));
        // Initial reconcile attaches FileWatcher to claudeProjectsDir
        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();

        Path liveFile = projectDir.resolve("live.jsonl");
        Files.writeString(liveFile, makeEventLine("req_live_1", "2026-12-09T07:00:00Z", 42, 99) + "\n", StandardCharsets.UTF_8);

        long deadline = System.currentTimeMillis() + 3_000L;
        long count = 0;
        while (System.currentTimeMillis() < deadline) {
            ingestWriter.flush();
            count = queryLong("SELECT COUNT(*) FROM usage_event WHERE event_id = 'cc:req_live_1'");
            if (count == 1L) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(count).isEqualTo(1L);
    }

    private static String makeEventLine(String reqId, String ts, long inTokens, long outTokens) {
        return """
                {"type":"assistant","timestamp":"%s","sessionId":"ses_test","requestId":"%s","cwd":"/Users/dev/Demo","message":{"id":"msg_%s","model":"claude-sonnet-4-6","usage":{"input_tokens":%d,"cache_read_input_tokens":0,"cache_creation_input_tokens":0,"output_tokens":%d}}}"""
                .formatted(ts, reqId, reqId, inTokens, outTokens);
    }

    private long queryLong(String sql) throws Exception {
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String queryString(String sql) throws Exception {
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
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
