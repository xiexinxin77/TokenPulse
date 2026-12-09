package dev.tokenpulse.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.luben.zstd.Zstd;
import dev.tokenpulse.ingest.FileIngestRunner;
import dev.tokenpulse.ingest.ReconcileScanner;
import dev.tokenpulse.store.DuckDbConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "tokenpulse.single-instance-lock=false",
        "ingest.enabled=false"
})
@AutoConfigureMockMvc
class AggregationPricingAndApiTest {

    @TempDir
    static Path tempRoot;

    static Path dataDir;
    static Path claudeDir;
    static Path codexArchiveDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws Exception {
        dataDir = tempRoot.resolve("data");
        claudeDir = tempRoot.resolve("claude-projects");
        codexArchiveDir = tempRoot.resolve("codex-archived");
        Files.createDirectories(dataDir);
        Files.createDirectories(claudeDir);
        Files.createDirectories(codexArchiveDir);

        registry.add("tokenpulse.data-dir", () -> dataDir.toAbsolutePath().toString());
        registry.add("sources.claude-code.enabled", () -> "true");
        registry.add("sources.claude-code.roots[0]", () -> claudeDir.toAbsolutePath().toString());
        registry.add("sources.codex.enabled", () -> "true");
        registry.add("sources.codex.roots[0]", () -> codexArchiveDir.toAbsolutePath().toString());
        registry.add("sources.antigravity.enabled", () -> "false");
        registry.add("sources.claude-desktop.enabled", () -> "false");
        registry.add("sources.claude-desktop.db", () -> tempRoot.resolve("no-cc-switch.db").toAbsolutePath().toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DuckDbConfig duckDb;

    @Autowired
    private ReconcileScanner reconcileScanner;

    @Autowired
    private FileIngestRunner ingestRunner;

    @Autowired
    private ObjectMapper objectMapper;

    private Path claudeSessionFile;
    private Path codexZstFile;

    @BeforeEach
    void setupFixtures() throws Exception {
        ingestRunner.awaitIdleAndFlush();
        ingestRunner.clearCache();
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("DELETE FROM usage_event");
                stmt.execute("DELETE FROM agg_hourly");
                stmt.execute("DELETE FROM session_summary");
                stmt.execute("DELETE FROM parse_error");
                stmt.execute("DELETE FROM source_file");
            }
        }
        // Reset pricing to empty before each test
        mockMvc.perform(put("/api/v1/pricing")
                        .header("Host", "127.0.0.1")
                        .header("X-TokenPulse", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"rules\":[]}"))
                .andExpect(status().isOk());

        cleanChildren(claudeDir);
        cleanChildren(codexArchiveDir);

        // Seed 3 Claude Code events (2 main + 1 subagent, with sensitive body text to verify raw masking)
        Path proj = Files.createDirectories(claudeDir.resolve("-Users-dev-TokenPulse"));
        claudeSessionFile = proj.resolve("ses_m3.jsonl");
        String ccLines = """
                {"type":"assistant","timestamp":"2026-12-09T02:10:00Z","sessionId":"ses_m3","requestId":"req_m3_1","cwd":"/Users/dev/TokenPulse","isSidechain":false,"message":{"id":"m1","model":"claude-opus-5-5","content":"SUPER_SECRET_USER_PROMPT","usage":{"input_tokens":100000,"cache_read_input_tokens":200000,"cache_creation_input_tokens":50000,"output_tokens":10000,"output_tokens_details":{"thinking_tokens":3000}}}}
                {"type":"assistant","timestamp":"2026-12-09T02:15:00Z","sessionId":"ses_m3","requestId":"req_m3_1","cwd":"/Users/dev/TokenPulse","isSidechain":false,"message":{"id":"m1","model":"claude-opus-5-5","content":"SUPER_SECRET_USER_PROMPT","usage":{"input_tokens":100000,"cache_read_input_tokens":200000,"cache_creation_input_tokens":50000,"output_tokens":20000,"output_tokens_details":{"thinking_tokens":5000}}}}
                {"type":"assistant","timestamp":"2026-12-09T03:20:00Z","sessionId":"ses_m3","requestId":"req_m3_2","cwd":"/Users/dev/TokenPulse","isSidechain":true,"message":{"id":"m2","model":"claude-sonnet-4-6","thinking":"PRIVATE_CHAIN_OF_THOUGHT","usage":{"input_tokens":50000,"cache_read_input_tokens":150000,"cache_creation_input_tokens":0,"output_tokens":5000}}}
                """;
        Files.writeString(claudeSessionFile, ccLines, StandardCharsets.UTF_8);

        // Seed 1 archived Codex .jsonl.zst file (3 events)
        byte[] codexGolden = getClass().getResourceAsStream("/fixtures/codex-golden.jsonl").readAllBytes();
        codexZstFile = codexArchiveDir.resolve("ses_codex_01.jsonl.zst");
        Files.write(codexZstFile, Zstd.compress(codexGolden));

        reconcileScanner.reconcileNow();
        ingestRunner.awaitIdleAndFlush();
    }

    @Test
    void hourlyAggregateAndSessionSummaryStrictlyEqualUsageEventTotals() throws Exception {
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement()) {
            long[] ev = readTotals(stmt, """
                    SELECT COUNT(*), SUM(input_uncached), SUM(cache_read), SUM(cache_write),
                           SUM(output), SUM(COALESCE(thinking, 0)),
                           SUM(CASE WHEN cost_source = 'unpriced' THEN 1 ELSE 0 END)
                    FROM usage_event
                    """);
            long[] agg = readTotals(stmt, """
                    SELECT SUM(requests), SUM(input_uncached), SUM(cache_read), SUM(cache_write),
                           SUM(output), SUM(thinking), SUM(unpriced_requests)
                    FROM agg_hourly
                    """);
            assertThat(ev[0]).isEqualTo(5L); // 2 claude-code (after upsert) + 3 codex
            assertThat(agg).containsExactly(ev);

            long[] ses = readTotals(stmt, "SELECT SUM(requests), SUM(total_tokens) FROM session_summary");
            assertThat(ses[0]).isEqualTo(5L);
            assertThat(ses[1]).isEqualTo(ev[1] + ev[2] + ev[3] + ev[4]);
        }
    }

    @Test
    void repricingUpdatesHistoricalUsageEventsHourlyAggregatesAndSessionsAtomically() throws Exception {
        // Initially all 3 models are unpriced
        mockMvc.perform(get("/api/v1/pricing").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unpricedModels.length()").value(3));

        // Update pricing for claude-opus-5-5 and claude-sonnet-4-6* (leave gpt-6.2-sol unpriced)
        String pricingPayload = """
                {
                  "version": 2,
                  "rules": [
                    { "match": "claude-opus-5-5", "input": 10, "output": 50, "cacheRead": 1, "cacheWrite5m": 12, "cacheWrite1h": null, "source": "manual" },
                    { "match": "claude-sonnet-4-6*", "input": 3, "output": 15, "cacheRead": 0.3, "cacheWrite5m": 3.75, "cacheWrite1h": null, "source": "manual" }
                  ]
                }
                """;
        mockMvc.perform(put("/api/v1/pricing")
                        .header("Host", "127.0.0.1")
                        .header("X-TokenPulse", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pricingPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedEvents").value(5))
                .andExpect(jsonPath("$.unpricedModels.length()").value(1))
                .andExpect(jsonPath("$.unpricedModels[0]").value("gpt-6.2-sol"));

        // Verify exact computed costs:
        // req_m3_1 (opus): 100k*$10 + 200k*$1 + 50k*$12 + 20k*$50 = (1M + 0.2M + 0.6M + 1M)/1M = $2.80
        // req_m3_2 (sonnet): 50k*$3 + 150k*$0.3 + 5k*$15 = (0.15M + 0.045M + 0.075M)/1M = $0.27
        // total = $3.07
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement()) {
            BigDecimal evCost = readBigDecimal(stmt, "SELECT SUM(cost_usd) FROM usage_event");
            BigDecimal aggCost = readBigDecimal(stmt, "SELECT SUM(cost_usd) FROM agg_hourly");
            BigDecimal sesCost = readBigDecimal(stmt, "SELECT SUM(cost_usd) FROM session_summary");
            assertThat(evCost).isEqualByComparingTo(new BigDecimal("3.07"));
            assertThat(aggCost).isEqualByComparingTo(new BigDecimal("3.07"));
            assertThat(sesCost).isEqualByComparingTo(new BigDecimal("3.07"));
        }

        // Verify pricing.json file permissions are 600
        String perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(dataDir.resolve("pricing.json")));
        assertThat(perms).isEqualTo("rw-------");
    }

    @Test
    void restApiSupportsOverviewTimeseriesBreakdownHeatmapCursorPaginationRawMaskingAndErrors() throws Exception {
        String from = "2026-12-09T00:00:00+08:00";
        String to = "2026-12-10T00:00:00+08:00";

        // 1. /meta
        mockMvc.perform(get("/api/v1/meta").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timezone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.modules.length()").value(2))
                .andExpect(jsonPath("$.models.length()").value(3));

        // 2. /overview (all vs main vs subagent)
        mockMvc.perform(get("/api/v1/overview")
                        .param("from", from).param("to", to)
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics.requests.value").value(5))
                .andExpect(jsonPath("$.metrics.sessions.value").value(2));

        mockMvc.perform(get("/api/v1/overview")
                        .param("from", from).param("to", to).param("subagent", "subagent")
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics.requests.value").value(1))
                .andExpect(jsonPath("$.metrics.output.value").value(5000));

        // 3. /timeseries with compare=prev and stackBy=module
        mockMvc.perform(get("/api/v1/timeseries")
                        .param("from", from).param("to", to)
                        .param("bucket", "hour").param("stackBy", "module").param("compare", "prev")
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points.length()").value(2)) // 10:00 and 11:00 Beijing Time
                .andExpect(jsonPath("$.previousPoints.length()").value(0));

        // 4. /breakdown
        mockMvc.perform(get("/api/v1/breakdown")
                        .param("from", from).param("to", to).param("dim", "model").param("metric", "tokens")
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3));

        // 5. /heatmap (02:10 UTC = 10:10 Beijing Time, 2026-12-09 is Wednesday -> dayOfWeek=3, hour=10)
        MvcResult hmRes = mockMvc.perform(get("/api/v1/heatmap")
                        .param("from", from).param("to", to).param("metric", "requests").param("agg", "sum")
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cells.length()").value(168))
                .andReturn();
        JsonNode cells = objectMapper.readTree(hmRes.getResponse().getContentAsString()).get("cells");
        double wed10 = 0;
        for (JsonNode cell : cells) {
            if (cell.get("dayOfWeek").asInt() == 3 && cell.get("hour").asInt() == 10) {
                wed10 = cell.get("value").asDouble();
            }
        }
        assertThat(wed10).isEqualTo(1.0); // req_m3_1 at 02:15Z -> 10:15+08:00

        // 6. /requests cursor pagination across 5 rows with limit=2 (3 pages, 0 duplicates)
        Set<String> collectedIds = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            var reqBuilder = get("/api/v1/requests")
                    .param("from", from).param("to", to).param("limit", "2")
                    .header("Host", "127.0.0.1");
            if (cursor != null) {
                reqBuilder.param("cursor", cursor);
            }
            MvcResult pageRes = mockMvc.perform(reqBuilder).andExpect(status().isOk()).andReturn();
            JsonNode pageJson = objectMapper.readTree(pageRes.getResponse().getContentAsString());
            for (JsonNode item : pageJson.get("items")) {
                assertThat(collectedIds.add(item.get("eventId").asText())).isTrue();
            }
            cursor = pageJson.path("nextCursor").isNull() ? null : pageJson.path("nextCursor").asText();
            pages++;
        } while (cursor != null);
        assertThat(collectedIds).hasSize(5);
        assertThat(pages).isEqualTo(3);

        // 7. /requests/{id} and /raw masking (plain .jsonl and archived .jsonl.zst)
        mockMvc.perform(get("/api/v1/requests/cc:req_m3_1").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.output").value(20000));

        mockMvc.perform(get("/api/v1/requests/cc:req_m3_1/raw").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revealed").value(false))
                .andExpect(jsonPath("$.raw", not(containsString("SUPER_SECRET_USER_PROMPT"))))
                .andExpect(jsonPath("$.raw", containsString("<已隐藏")));

        mockMvc.perform(get("/api/v1/requests/cc:req_m3_1/raw").param("reveal", "true").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revealed").value(true))
                .andExpect(jsonPath("$.raw", containsString("SUPER_SECRET_USER_PROMPT")));

        // Raw read from .jsonl.zst archive works cleanly too!
        mockMvc.perform(get("/api/v1/requests/codex:ses_codex_01:28180/raw").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.raw", containsString("28180")));

        // Delete source file -> /raw returns 410 Gone (Section 10)
        Files.delete(claudeSessionFile);
        mockMvc.perform(get("/api/v1/requests/cc:req_m3_1/raw").header("Host", "127.0.0.1"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.error.code").value("GONE"));

        // 8. /sessions, /sessions/{module}/{id}, /sources, /search, and 400 validation
        mockMvc.perform(get("/api/v1/sessions").param("from", from).param("to", to).header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));

        mockMvc.perform(get("/api/v1/sessions/claude-code/ses_m3").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));

        mockMvc.perform(get("/api/v1/sources").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(4));

        mockMvc.perform(get("/api/v1/search").param("q", "TokenPulse").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projects[0]").value("TokenPulse"));

        mockMvc.perform(post("/api/v1/sources/codex/rescan")
                        .header("Host", "127.0.0.1")
                        .header("X-TokenPulse", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("rescanned"));

        // Bad query params -> 400 with unified error envelope
        mockMvc.perform(get("/api/v1/overview")
                        .param("from", "2026-12-10T00:00:00Z").param("to", "2026-12-09T00:00:00Z")
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));
    }

    private static long[] readTotals(Statement stmt, String sql) throws Exception {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            int cols = rs.getMetaData().getColumnCount();
            long[] out = new long[cols];
            for (int i = 0; i < cols; i++) {
                out[i] = rs.getLong(i + 1);
            }
            return out;
        }
    }

    private static BigDecimal readBigDecimal(Statement stmt, String sql) throws Exception {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getBigDecimal(1);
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
