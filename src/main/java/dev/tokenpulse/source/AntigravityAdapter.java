package dev.tokenpulse.source;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.config.SourceProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@Component
public class AntigravityAdapter implements SourceAdapter {

    public static final String MODULE_ID = "antigravity";

    private final ObjectMapper objectMapper;

    public AntigravityAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String moduleId() {
        return MODULE_ID;
    }

    @Override
    public List<SourceRoot> roots(SourceProperties properties) {
        return properties.resolvedRoots().stream()
                .map(root -> new SourceRoot(root, "*/.system_generated/logs/transcript.jsonl"))
                .toList();
    }

    @Override
    public boolean accepts(Path file) {
        if (file == null || file.getFileName() == null) {
            return false;
        }
        // Strictly accept transcript.jsonl and exclude transcript_full.jsonl and all other files.
        return "transcript.jsonl".equals(file.getFileName().toString());
    }

    @Override
    public LineParser open(Path file, JsonNode savedState) {
        String sessionDir = extractSessionDir(file);
        return (line, ref) -> parseLine(line, ref, sessionDir);
    }

    private LineResult parseLine(String line, LineRef ref, String sessionDir) {
        if (line == null || line.isBlank()) {
            return LineResult.skip();
        }
        String trimmed = line.trim();
        if (trimmed.charAt(0) != '{') {
            return LineResult.error("malformed_json", "line does not start with JSON object");
        }
        // Fast substring pre-filter (Section 4 & 6)
        if (!trimmed.contains("\"PLANNER_RESPONSE\"")
                || !trimmed.contains("\"MODEL\"")
                || !trimmed.contains("\"DONE\"")) {
            return LineResult.skip();
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(trimmed);
        } catch (JsonProcessingException ex) {
            return LineResult.error("malformed_json", "invalid JSON syntax");
        }
        if (!root.isObject()) {
            return LineResult.error("malformed_json", "expected JSON object");
        }

        if (!"MODEL".equals(textOrNull(root, "source"))
                || !"PLANNER_RESPONSE".equals(textOrNull(root, "type"))
                || !"DONE".equals(textOrNull(root, "status"))) {
            return LineResult.skip();
        }

        Long stepIndex = nonNegativeLong(root, "step_index", true);
        if (stepIndex == null) {
            return LineResult.error("schema_mismatch", "missing or invalid field: step_index");
        }

        String tsRaw = textOrNull(root, "created_at");
        if (tsRaw == null) {
            return LineResult.error("schema_mismatch", "missing required field: created_at");
        }
        Instant ts;
        try {
            ts = OffsetDateTime.parse(tsRaw).toInstant();
        } catch (DateTimeParseException ex) {
            return LineResult.error("schema_mismatch", "invalid field format: created_at");
        }

        String model = textOrNull(root, "model");
        if (model == null) {
            return LineResult.error("schema_mismatch", "missing required field: model");
        }

        Long inputUncached = nonNegativeLong(root, "input_tokens", true);
        Long output = nonNegativeLong(root, "output_tokens", true);
        Long cacheRead = nonNegativeLong(root, "cache_read_tokens", false);
        if (inputUncached == null || output == null || cacheRead == null) {
            return LineResult.error("schema_mismatch", "missing or invalid token counts");
        }

        String eventId = "antigravity:" + sessionDir + ":" + stepIndex;
        UsageEvent event = new UsageEvent(
                eventId,
                ts,
                MODULE_ID,
                null, // No cwd in Antigravity transcript (Section 4 & 17)
                null,
                null,
                sessionDir,
                model,
                null,
                false,
                inputUncached,
                cacheRead,
                0L,
                null,
                output,
                null,
                null,
                null,
                null,
                null,
                "unpriced",
                null,
                ref.fileId(),
                ref.byteOffset(),
                ref.lineNo(),
                ref.lineLen(),
                Instant.now()
        );
        return LineResult.event(event);
    }

    /**
     * Resolves {@code <sessionDir>} from {@code .../<sessionDir>/.system_generated/logs/transcript.jsonl},
     * falling back to the immediate parent folder name for flat test paths.
     */
    static String extractSessionDir(Path file) {
        if (file == null) {
            return "unknown";
        }
        Path parent = file.getParent();
        if (parent != null && parent.getFileName() != null && "logs".equals(parent.getFileName().toString())) {
            Path sysGen = parent.getParent();
            if (sysGen != null && sysGen.getFileName() != null
                    && ".system_generated".equals(sysGen.getFileName().toString())) {
                Path session = sysGen.getParent();
                if (session != null && session.getFileName() != null) {
                    return session.getFileName().toString();
                }
            }
        }
        if (parent != null && parent.getFileName() != null) {
            return parent.getFileName().toString();
        }
        return "unknown";
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode val = node.get(field);
        if (val == null || val.isNull() || !val.isTextual()) {
            return null;
        }
        String text = val.asText().trim();
        return text.isEmpty() ? null : text;
    }

    private static Long nonNegativeLong(JsonNode obj, String field, boolean required) {
        JsonNode val = obj.get(field);
        if (val == null || val.isNull()) {
            return required ? null : 0L;
        }
        if (!val.isIntegralNumber()) {
            return null;
        }
        long n = val.asLong();
        return n >= 0L ? n : null;
    }
}
