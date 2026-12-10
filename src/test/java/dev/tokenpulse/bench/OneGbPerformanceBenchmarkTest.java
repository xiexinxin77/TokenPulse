package dev.tokenpulse.bench;

import dev.tokenpulse.api.QueryFilter;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.ingest.FileIngestRunner;
import dev.tokenpulse.ingest.ReconcileScanner;
import dev.tokenpulse.store.AggregateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Standalone 1 GB synthetic log benchmark verifying Section 12 performance targets under -Xmx512m.
 * Run with: {@code ./mvnw test -Pbenchmark -Dskip.frontend=true}
 */
@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "ingest.enabled=false",
        "anomaly.enabled=false",
        "sources.claude-code.enabled=true",
        "sources.codex.enabled=false",
        "sources.antigravity.enabled=false",
        "sources.claude-desktop.enabled=false"
})
class OneGbPerformanceBenchmarkTest {

    private static final long TARGET_BYTES = 1_073_741_824L; // 1.00 GiB
    private static final int DAYS = 90;

    @TempDir
    static Path tempDir;

    private static Path claudeRoot;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws IOException {
        claudeRoot = tempDir.resolve("claude-projects");
        Files.createDirectories(claudeRoot);
        registry.add("tokenpulse.data-dir", () -> tempDir.resolve("data").toString());
        registry.add("sources.claude-code.roots[0]", () -> claudeRoot.toString());
    }

    @Autowired
    private ReconcileScanner reconcileScanner;

    @Autowired
    private FileIngestRunner ingestRunner;

    @Autowired
    private AggregateRepository aggregateRepository;

    @Test
    void meetsSection12PerformanceTargetsOnOneGigabyteLogs() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        GeneratedCorpus corpus = generateSyntheticOneGbLogs(claudeRoot, now);
        System.out.printf("Generated synthetic corpus: %.2f GiB across %d files (%d assistant usage events)%n",
                corpus.totalBytes / (1024.0 * 1024.0 * 1024.0), DAYS, corpus.expectedEvents);
        assertThat(corpus.totalBytes).isGreaterThanOrEqualTo(TARGET_BYTES);

        // Start full backfill (reconcileNow sorts newest mtime first so recent day arrives first).
        long tStart = System.nanoTime();
        reconcileScanner.reconcileNow();

        // Measure time until recent day data becomes queryable (target <= 5s).
        QueryFilter recentDayFilter = new QueryFilter(
                now.minus(Duration.ofHours(36)), now.plus(Duration.ofHours(1)),
                List.of(), List.of(), List.of(), QueryFilter.SubagentMode.ALL);
        long firstRecentDayMs = -1L;
        while (Duration.ofNanos(System.nanoTime() - tStart).toMillis() < 15_000) {
            AggregateRepository.OverviewTotals recent = aggregateRepository.fetchOverviewTotals(recentDayFilter);
            if (recent.requests() > 0) {
                firstRecentDayMs = Duration.ofNanos(System.nanoTime() - tStart).toMillis();
                break;
            }
            Thread.sleep(50);
        }

        ingestRunner.awaitIdleAndFlush();
        long totalBackfillMs = Duration.ofNanos(System.nanoTime() - tStart).toMillis();

        // Verify all events ingested cleanly
        QueryFilter range90d = new QueryFilter(
                now.minus(Duration.ofDays(91)), now.plus(Duration.ofHours(1)),
                List.of(), List.of(), List.of(), QueryFilter.SubagentMode.ALL);
        AggregateRepository.OverviewTotals totals90d = aggregateRepository.fetchOverviewTotals(range90d);

        // Warmup
        for (int i = 0; i < 3; i++) {
            aggregateRepository.fetchTimeseries(range90d, "tokens", "day", "tokenType");
            aggregateRepository.fetchHeatmap(range90d, "tokens", "sum");
            aggregateRepository.fetchBreakdown(range90d, "model", "cost", 20);
        }

        // Measure 90d chart queries p95 (target < 100 ms)
        int iterations = 30;
        long[] tsLat = new long[iterations];
        long[] hmLat = new long[iterations];
        long[] bdLat = new long[iterations];
        long[] ovLat = new long[iterations];
        for (int i = 0; i < iterations; i++) {
            long t0 = System.nanoTime();
            aggregateRepository.fetchTimeseries(range90d, "tokens", "day", "tokenType");
            tsLat[i] = (System.nanoTime() - t0) / 1_000_000L;

            t0 = System.nanoTime();
            aggregateRepository.fetchHeatmap(range90d, "tokens", "sum");
            hmLat[i] = (System.nanoTime() - t0) / 1_000_000L;

            t0 = System.nanoTime();
            aggregateRepository.fetchBreakdown(range90d, "model", "cost", 20);
            bdLat[i] = (System.nanoTime() - t0) / 1_000_000L;

            t0 = System.nanoTime();
            aggregateRepository.fetchOverviewTotals(range90d);
            ovLat[i] = (System.nanoTime() - t0) / 1_000_000L;
        }

        // Measure cursor pagination p95 across 30 pages (target < 150 ms)
        long[] pageLat = new long[iterations];
        String cursor = null;
        for (int i = 0; i < iterations; i++) {
            long t0 = System.nanoTime();
            Map<String, Object> page = aggregateRepository.fetchRequests(
                    range90d, "ts", "desc", cursor, 100, null, null);
            pageLat[i] = (System.nanoTime() - t0) / 1_000_000L;
            cursor = (String) page.get("nextCursor");
            if (cursor == null) {
                break;
            }
        }

        Runtime rt = Runtime.getRuntime();
        long maxHeapMb = rt.maxMemory() / (1024 * 1024);
        long usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);

        long tsP95 = percentile95(tsLat);
        long hmP95 = percentile95(hmLat);
        long bdP95 = percentile95(bdLat);
        long ovP95 = percentile95(ovLat);
        long pageP95 = percentile95(pageLat);

        System.out.println("=== 1 GB Benchmark Results (Section 12) ===");
        System.out.printf("Recent day visible in : %d ms (target <= 5,000 ms)%n", firstRecentDayMs);
        System.out.printf("1 GiB total backfill  : %d ms (target <= 60,000 ms)%n", totalBackfillMs);
        System.out.printf("Ingested usage events : %d / %d%n", totals90d.requests(), corpus.expectedEvents);
        System.out.printf("90d timeseries p95    : %d ms (target < 100 ms)%n", tsP95);
        System.out.printf("90d heatmap p95       : %d ms (target < 100 ms)%n", hmP95);
        System.out.printf("90d breakdown p95     : %d ms (target < 100 ms)%n", bdP95);
        System.out.printf("90d overview p95      : %d ms (target < 100 ms)%n", ovP95);
        System.out.printf("Cursor pagination p95 : %d ms (target < 150 ms)%n", pageP95);
        System.out.printf("JVM Heap used / max   : %d MB / %d MB%n", usedHeapMb, maxHeapMb);

        assertThat(totals90d.requests()).isEqualTo(corpus.expectedEvents);
        assertThat(firstRecentDayMs).isBetween(0L, 5_000L);
        assertThat(totalBackfillMs).isLessThanOrEqualTo(60_000L);
        assertThat(tsP95).isLessThan(100L);
        assertThat(hmP95).isLessThan(100L);
        assertThat(bdP95).isLessThan(100L);
        assertThat(ovP95).isLessThan(100L);
        assertThat(pageP95).isLessThan(150L);
    }

    private static GeneratedCorpus generateSyntheticOneGbLogs(Path root, Instant now) throws IOException {
        Path projDir = root.resolve("-Users-bench-TokenPulse");
        Files.createDirectories(projDir);

        // Large non-usage line (~8 KB tool_result payload) mirroring real Claude Code transcript proportions.
        String filler = "x".repeat(8192);
        byte[] nonUsageLine = ("{\"type\":\"user\",\"timestamp\":\"2026-01-01T00:00:00Z\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"content\":\""
                + filler + "\"}]}}\n").getBytes(StandardCharsets.UTF_8);

        String[] models = {
                "claude-sonnet-4-6",
                "claude-opus-4-6",
                "claude-haiku-4-5-20251001"
        };
        String[] projects = {
                "/Users/bench/TokenPulse",
                "/Users/bench/kmos-ai-web",
                "/Users/bench/api-gateway"
        };

        long bytesPerFile = (TARGET_BYTES / DAYS) + 65_536L;
        long totalBytes = 0L;
        long totalEvents = 0L;

        for (int dayIdx = 0; dayIdx < DAYS; dayIdx++) {
            Instant dayBase = now.minus(dayIdx, ChronoUnit.DAYS);
            Path file = projDir.resolve(String.format("session-day-%02d.jsonl", dayIdx));
            long fileBytes = 0L;
            int turn = 0;

            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 65_536)) {
                while (fileBytes < bytesPerFile) {
                    // 1 usage turn paired with 1 large non-usage line (~8.5 KB / pair -> ~125k events across 1 GiB)
                    out.write(nonUsageLine);
                    fileBytes += nonUsageLine.length;

                    Instant ts = dayBase.minus((turn % 24) * 3600L + (turn % 50) * 60L, ChronoUnit.SECONDS);
                    String model = models[(dayIdx + turn) % models.length];
                    String cwd = projects[(dayIdx + turn) % projects.length];
                    String sessionId = "sess-" + dayIdx + "-" + (turn / 25);
                    String reqId = "req-" + dayIdx + "-" + turn;
                    String line = "{\"type\":\"assistant\",\"timestamp\":\"" + ts
                            + "\",\"sessionId\":\"" + sessionId
                            + "\",\"cwd\":\"" + cwd
                            + "\",\"requestId\":\"" + reqId
                            + "\",\"message\":{\"id\":\"msg-" + reqId
                            + "\",\"role\":\"assistant\",\"model\":\"" + model
                            + "\",\"usage\":{\"input_tokens\":" + (400 + (turn % 500))
                            + ",\"cache_read_input_tokens\":" + (12_000 + (turn % 4000))
                            + ",\"cache_creation_input_tokens\":500,\"output_tokens\":" + (250 + (turn % 300))
                            + "}}}\n";
                    byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                    out.write(bytes);
                    fileBytes += bytes.length;
                    totalEvents++;
                    turn++;
                }
            }
            // Set realistic descending mtimes so day 0 (today) is newest and backfilled first.
            Files.setLastModifiedTime(file, FileTime.from(dayBase));
            totalBytes += fileBytes;
        }
        return new GeneratedCorpus(totalBytes, totalEvents);
    }

    private static long percentile95(long[] values) {
        long[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        int idx = Math.min(copy.length - 1, (int) Math.ceil(copy.length * 0.95) - 1);
        return copy[Math.max(0, idx)];
    }

    private record GeneratedCorpus(long totalBytes, long expectedEvents) {
    }
}
