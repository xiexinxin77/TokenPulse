package dev.tokenpulse.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MultiSourceAdaptersTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CodexAdapter codexAdapter = new CodexAdapter(objectMapper);
    private final AntigravityAdapter antigravityAdapter = new AntigravityAdapter(objectMapper);

    @Test
    void codexGoldenFixtureParsesThreeEventsSkipsDuplicateSnapshotAndRestoresState() throws Exception {
        byte[] bytes = getClass().getResourceAsStream("/fixtures/codex-golden.jsonl").readAllBytes();
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();

        Path fakeFile = Path.of("/tmp/.codex/sessions/2026/12/09/ses_codex_01.jsonl");
        LineParser parser = codexAdapter.open(fakeFile, null);
        List<UsageEvent> events = new ArrayList<>();

        // Parse first 4 lines (session_meta, turn_context, null info, first token_count)
        for (int i = 0; i < 4; i++) {
            LineResult res = parser.parse(lines.get(i), new LineRef(fakeFile, 1, i * 100L, i + 1, lines.get(i).length()));
            if (res.kind() == LineResult.Kind.EVENT) {
                events.add(res.event());
            }
        }
        assertThat(events).hasSize(1);

        // Simulate incremental checkpoint reload using saved parser state
        JsonNode savedState = parser.state();
        LineParser resumed = codexAdapter.open(fakeFile, savedState);
        for (int i = 4; i < lines.size(); i++) {
            LineResult res = resumed.parse(lines.get(i), new LineRef(fakeFile, 1, i * 100L, i + 1, lines.get(i).length()));
            if (res.kind() == LineResult.Kind.EVENT) {
                events.add(res.event());
            }
        }

        // Section 4 golden expectations: 3 events
        assertThat(events).hasSize(3);

        assertThat(events.get(0).eventId()).isEqualTo("codex:ses_codex_01:28180");
        assertThat(events.get(0).inputUncached()).isEqualTo(8_073L);
        assertThat(events.get(0).cacheRead()).isEqualTo(20_096L);
        assertThat(events.get(0).cacheWrite()).isEqualTo(0L);
        assertThat(events.get(0).output()).isEqualTo(11L);
        assertThat(events.get(0).project()).isEqualTo("TokenPulse");
        assertThat(events.get(0).model()).isEqualTo("gpt-6.2-sol");

        assertThat(events.get(1).eventId()).isEqualTo("codex:ses_codex_01:56596");
        assertThat(events.get(1).inputUncached()).isEqualTo(276L);
        assertThat(events.get(1).cacheRead()).isEqualTo(28_032L);
        assertThat(events.get(1).output()).isEqualTo(108L);
        assertThat(events.get(1).thinking()).isEqualTo(40L);

        assertThat(events.get(2).eventId()).isEqualTo("codex:ses_codex_01:90281");
        assertThat(events.get(2).inputUncached()).isEqualTo(656L);
        assertThat(events.get(2).cacheRead()).isEqualTo(32_896L);
        assertThat(events.get(2).output()).isEqualTo(133L);
        assertThat(events.get(2).thinking()).isEqualTo(55L);
    }

    @Test
    void codexAddsReasoningWhenLastUsageExcludesReasoning() {
        Path fakeFile = Path.of("/tmp/.codex/sessions/ses_r.jsonl");
        LineParser parser = codexAdapter.open(fakeFile, null);
        parser.parse("{\"timestamp\":\"2026-12-09T03:00:00Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"ses_r\"}}",
                new LineRef(fakeFile, 1, 0, 1, 10));
        parser.parse("{\"timestamp\":\"2026-12-09T03:00:01Z\",\"type\":\"turn_context\",\"payload\":{\"model\":\"gpt-5-codex\"}}",
                new LineRef(fakeFile, 1, 10, 2, 10));

        String line = """
                {"timestamp":"2026-12-09T03:00:02Z","type":"event_msg","payload":{"type":"token_count","info":{"last_usage_includes_reasoning":false,"last_token_usage":{"input_tokens":1000,"cached_input_tokens":200,"output_tokens":50,"reasoning_output_tokens":30},"total_token_usage":{"total_tokens":1080}}}}""";
        LineResult res = parser.parse(line, new LineRef(fakeFile, 1, 20, 3, line.length()));
        assertThat(res.kind()).isEqualTo(LineResult.Kind.EVENT);
        assertThat(res.event().inputUncached()).isEqualTo(800L);
        assertThat(res.event().output()).isEqualTo(80L);
        assertThat(res.event().thinking()).isEqualTo(30L);
    }

    @Test
    void antigravityGoldenFixtureParsesThreeEventsAndExcludesTranscriptFull() throws Exception {
        Path validPath = Path.of("/Users/dev/.gemini/antigravity/brain/conv-abc-123/.system_generated/logs/transcript.jsonl");
        Path fullPath = Path.of("/Users/dev/.gemini/antigravity/brain/conv-abc-123/.system_generated/logs/transcript_full.jsonl");
        assertThat(antigravityAdapter.accepts(validPath)).isTrue();
        assertThat(antigravityAdapter.accepts(fullPath)).isFalse();

        byte[] bytes = getClass().getResourceAsStream("/fixtures/antigravity-golden.jsonl").readAllBytes();
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();

        LineParser parser = antigravityAdapter.open(validPath, null);
        List<UsageEvent> events = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            LineResult res = parser.parse(lines.get(i), new LineRef(validPath, 2, i * 100L, i + 1, lines.get(i).length()));
            if (res.kind() == LineResult.Kind.EVENT) {
                events.add(res.event());
            }
        }

        // Section 4 golden expectations: 3 events
        assertThat(events).hasSize(3);

        assertThat(events.get(0).eventId()).isEqualTo("antigravity:conv-abc-123:1");
        assertThat(events.get(0).sessionId()).isEqualTo("conv-abc-123");
        assertThat(events.get(0).project()).isNull();
        assertThat(events.get(0).inputUncached()).isEqualTo(24_884L);
        assertThat(events.get(0).cacheRead()).isEqualTo(0L);
        assertThat(events.get(0).cacheWrite()).isEqualTo(0L);
        assertThat(events.get(0).output()).isEqualTo(4_766L);

        assertThat(events.get(1).eventId()).isEqualTo("antigravity:conv-abc-123:3");
        assertThat(events.get(1).inputUncached()).isEqualTo(5_236L);
        assertThat(events.get(1).cacheRead()).isEqualTo(24_492L);
        assertThat(events.get(1).output()).isEqualTo(1_940L);

        assertThat(events.get(2).eventId()).isEqualTo("antigravity:conv-abc-123:4");
        assertThat(events.get(2).inputUncached()).isEqualTo(2_096L);
        assertThat(events.get(2).cacheRead()).isEqualTo(29_651L);
        assertThat(events.get(2).output()).isEqualTo(495L);
    }
}
