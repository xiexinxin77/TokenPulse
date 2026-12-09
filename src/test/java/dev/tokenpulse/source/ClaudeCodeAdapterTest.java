package dev.tokenpulse.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClaudeCodeAdapterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ClaudeCodeAdapter adapter = new ClaudeCodeAdapter(objectMapper);

    @Test
    void parsesGoldenFixtureWithExpectedCountsAndDeduplication() throws Exception {
        byte[] bytes = getClass().getResourceAsStream("/fixtures/claude-code-golden.jsonl").readAllBytes();
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
        assertThat(lines).hasSize(3);

        Path fakePath = Path.of("/tmp/.claude/projects/-Users-dev-projects-TokenPulse/ses_golden_01.jsonl");
        LineParser parser = adapter.open(fakePath, null);
        Map<String, UsageEvent> deduped = new LinkedHashMap<>();

        long offset = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int len = line.getBytes(StandardCharsets.UTF_8).length;
            LineResult res = parser.parse(line, new LineRef(fakePath, 1, offset, i + 1, len));
            assertThat(res.kind()).isEqualTo(LineResult.Kind.EVENT);
            UsageEvent e = res.event();
            UsageEvent existing = deduped.get(e.eventId());
            if (existing == null || UsageEvent.shouldReplace(existing, e)) {
                deduped.put(e.eventId(), e);
            }
            offset += len + 1;
        }

        // Section 4 golden expectation: 3 lines -> 2 events
        assertThat(deduped).hasSize(2);

        UsageEvent turnA = deduped.get("cc:req_turn_a");
        assertThat(turnA).isNotNull();
        assertThat(turnA.inputUncached()).isEqualTo(2L);
        assertThat(turnA.cacheRead()).isEqualTo(0L);
        assertThat(turnA.cacheWrite()).isEqualTo(61_470L);
        assertThat(turnA.cacheWrite1h()).isEqualTo(61_470L);
        assertThat(turnA.output()).isEqualTo(894L);
        assertThat(turnA.thinking()).isEqualTo(412L);
        assertThat(turnA.project()).isEqualTo("TokenPulse");
        assertThat(turnA.isSubagent()).isFalse();

        UsageEvent turnB = deduped.get("cc:req_turn_b");
        assertThat(turnB).isNotNull();
        assertThat(turnB.inputUncached()).isEqualTo(14L);
        assertThat(turnB.cacheRead()).isEqualTo(61_470L);
        assertThat(turnB.cacheWrite()).isEqualTo(1_280L);
        assertThat(turnB.cacheWrite1h()).isEqualTo(0L);
        assertThat(turnB.output()).isEqualTo(512L);
    }

    @Test
    void handlesFallbacksSubagentsSkipsAndErrorsWithoutLeakingContent() {
        Path subPath = Path.of("/tmp/.claude/projects/-Users-dev-TokenPulse/ses_1/subagents/agent-a1.jsonl");
        LineParser parser = adapter.open(subPath, null);

        // 1. Missing requestId falls back to message.id; missing cwd decodes encoded parent dir; subagent path sets flag
        String fallbackLine = """
                {"type":"assistant","timestamp":"2026-12-09T03:00:00Z","sessionId":"ses_1","message":{"id":"msg_fallback","model":"claude-sonnet-4-6","usage":{"input_tokens":10,"output_tokens":20}}}""";
        LineResult r1 = parser.parse(fallbackLine, new LineRef(subPath, 2, 0, 1, fallbackLine.length()));
        assertThat(r1.kind()).isEqualTo(LineResult.Kind.EVENT);
        assertThat(r1.event().eventId()).isEqualTo("cc:msg_fallback");
        assertThat(r1.event().project()).isEqualTo("TokenPulse");
        assertThat(r1.event().isSubagent()).isTrue();

        // 2. Non-usage user line is skipped
        String userLine = """
                {"type":"user","timestamp":"2026-12-09T03:00:01Z","message":{"role":"user","content":"secret prompt"}}""";
        assertThat(parser.parse(userLine, new LineRef(subPath, 2, 0, 2, userLine.length())).kind())
                .isEqualTo(LineResult.Kind.SKIP);

        // 3. Synthetic assistant error turn is skipped
        String syntheticLine = """
                {"type":"assistant","timestamp":"2026-12-09T03:00:02Z","message":{"id":"msg_syn","model":"<synthetic>","usage":{"input_tokens":0,"output_tokens":0}}}""";
        assertThat(parser.parse(syntheticLine, new LineRef(subPath, 2, 0, 3, syntheticLine.length())).kind())
                .isEqualTo(LineResult.Kind.SKIP);

        // 4. Malformed JSON records error without leaking line body
        String badJson = "{\"type\":\"assistant\",\"message\":{\"usage\":{\"secret_code\":\"TOP_SECRET\"";
        LineResult rBad = parser.parse(badJson, new LineRef(subPath, 2, 0, 4, badJson.length()));
        assertThat(rBad.kind()).isEqualTo(LineResult.Kind.ERROR);
        assertThat(rBad.errorCode()).isEqualTo("malformed_json");
        assertThat(rBad.errorMessage()).doesNotContain("TOP_SECRET");

        // 5. Missing required field records schema_mismatch
        String missingModel = """
                {"type":"assistant","timestamp":"2026-12-09T03:00:03Z","requestId":"req_x","message":{"usage":{"input_tokens":5,"output_tokens":5}}}""";
        LineResult rMissing = parser.parse(missingModel, new LineRef(subPath, 2, 0, 5, missingModel.length()));
        assertThat(rMissing.kind()).isEqualTo(LineResult.Kind.ERROR);
        assertThat(rMissing.errorCode()).isEqualTo("schema_mismatch");
    }
}
