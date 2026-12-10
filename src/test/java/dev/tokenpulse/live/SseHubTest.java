package dev.tokenpulse.live;

import dev.tokenpulse.source.UsageEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "ingest.enabled=false",
        "sources.claude-code.enabled=false",
        "sources.codex.enabled=false",
        "sources.antigravity.enabled=false",
        "sources.claude-desktop.enabled=false"
})
@AutoConfigureMockMvc
class SseHubTest {

    private static Path tempDataDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws IOException {
        tempDataDir = Files.createTempDirectory("tokenpulse-sse-test-");
        registry.add("tokenpulse.data-dir", () -> tempDataDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void capsUsageBatchAt200AndFiltersByModule() {
        SseHub hub = new SseHub();
        try {
            SseEmitter allClient = hub.register(List.of());
            SseEmitter codexClient = hub.register(List.of("codex"));
            assertThat(hub.subscriberCount()).isEqualTo(2);

            List<UsageEvent> batch = new ArrayList<>();
            Instant now = Instant.parse("2026-04-10T02:00:00Z");
            for (int i = 0; i < 250; i++) {
                String mod = i < 220 ? "claude-code" : "codex";
                batch.add(new UsageEvent(
                        mod + ":e-" + i,
                        now.plusSeconds(i),
                        mod,
                        "TokenPulse",
                        null,
                        null,
                        "sess-1",
                        "claude-sonnet-4-6",
                        null,
                        false,
                        100,
                        50,
                        10,
                        null,
                        40,
                        null,
                        null,
                        null,
                        null,
                        new BigDecimal("0.00120000"),
                        "computed",
                        "claude-sonnet-4-6",
                        1,
                        i * 100L,
                        i + 1L,
                        80,
                        now));
            }

            hub.publishUsageBatch(batch, Set.of(LocalDateTime.of(2026, 4, 10, 2, 0)));
            Map<String, Object> summary = SseHub.toUsageSummary(batch.get(0));
            assertThat(summary.get("totalTokens")).isEqualTo(200L);
            assertThat(summary.get("ts")).isEqualTo("2026-04-10T10:00+08:00");

            Map<String, Object> agg = SseHub.buildAggregatesPayload(
                    Set.of(LocalDateTime.of(2026, 4, 10, 2, 0)),
                    Set.of("claude-code", "codex"),
                    250);
            assertThat(agg.get("from")).isEqualTo("2026-04-10T10:00+08:00");
            assertThat(agg.get("to")).isEqualTo("2026-04-10T11:00+08:00");
            assertThat(agg.get("count")).isEqualTo(250);

            allClient.complete();
            codexClient.complete();
        } finally {
            hub.shutdown();
        }
    }

    @Test
    void streamEndpointOpensSseAndRejectsRemoteHost() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/stream")
                        .header("Host", "127.0.0.1")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);

        mockMvc.perform(get("/api/v1/stream")
                        .header("Host", "evil.example.com")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isForbidden());
    }
}
