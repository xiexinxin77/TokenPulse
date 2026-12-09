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
public class ClaudeCodeAdapter implements SourceAdapter {

    public static final String MODULE_ID = "claude-code";
    private static final String SYNTHETIC_MODEL = "<synthetic>";

    private final ObjectMapper objectMapper;

    public ClaudeCodeAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String moduleId() {
        return MODULE_ID;
    }

    @Override
    public List<SourceRoot> roots(SourceProperties properties) {
        return properties.resolvedRoots().stream()
                .map(root -> new SourceRoot(root, "**/*.jsonl"))
                .toList();
    }

    @Override
    public boolean accepts(Path file) {
        if (file == null || file.getFileName() == null) {
            return false;
        }
        String name = file.getFileName().toString();
        return name.endsWith(".jsonl") && !name.startsWith(".");
    }

    @Override
    public LineParser open(Path file, JsonNode savedState) {
        boolean subagentByPath = isSubagentPath(file);
        return (line, ref) -> parseLine(line, ref, subagentByPath);
    }

    private LineResult parseLine(String line, LineRef ref, boolean subagentByPath) {
        if (line == null || line.isBlank()) {
            return LineResult.skip();
        }
        String trimmed = line.trim();
        if (trimmed.charAt(0) != '{') {
            return LineResult.error("malformed_json", "line does not start with JSON object");
        }
        // Fast substring pre-filter (Section 6 & 12): skip non-usage lines without JSON parsing.
        if (!trimmed.contains("\"usage\"") || !trimmed.contains("\"assistant\"")) {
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

        if (!"assistant".equals(textOrNull(root, "type"))) {
            return LineResult.skip();
        }
        JsonNode message = root.path("message");
        if (!message.isObject()) {
            return LineResult.skip();
        }
        JsonNode usage = message.path("usage");
        if (!usage.isObject()) {
            return LineResult.skip();
        }

        String model = textOrNull(message, "model");
        if (SYNTHETIC_MODEL.equals(model)) {
            return LineResult.skip();
        }
        if (model == null) {
            return LineResult.error("schema_mismatch", "missing required field: message.model");
        }

        String key = firstNonBlank(textOrNull(root, "requestId"), textOrNull(message, "id"));
        if (key == null) {
            return LineResult.error("schema_mismatch", "missing required field: requestId / message.id");
        }
        String eventId = "cc:" + key;

        String tsRaw = textOrNull(root, "timestamp");
        if (tsRaw == null) {
            return LineResult.error("schema_mismatch", "missing required field: timestamp");
        }
        Instant ts;
        try {
            ts = OffsetDateTime.parse(tsRaw).toInstant();
        } catch (DateTimeParseException ex) {
            return LineResult.error("schema_mismatch", "invalid field format: timestamp");
        }

        Long inputUncached = nonNegativeLong(usage, "input_tokens", true);
        if (inputUncached == null) {
            return LineResult.error("schema_mismatch", "missing or invalid field: usage.input_tokens");
        }
        Long output = nonNegativeLong(usage, "output_tokens", true);
        if (output == null) {
            return LineResult.error("schema_mismatch", "missing or invalid field: usage.output_tokens");
        }
        Long cacheRead = nonNegativeLong(usage, "cache_read_input_tokens", false);
        if (cacheRead == null) {
            return LineResult.error("schema_mismatch", "invalid field: usage.cache_read_input_tokens");
        }
        Long cacheWrite = nonNegativeLong(usage, "cache_creation_input_tokens", false);
        if (cacheWrite == null) {
            return LineResult.error("schema_mismatch", "invalid field: usage.cache_creation_input_tokens");
        }

        Long cacheWrite1h = optionalNonNegativeLong(usage.path("cache_creation"), "ephemeral_1h_input_tokens");
        if (cacheWrite == 0L && usage.path("cache_creation").isObject()) {
            Long cw5m = optionalNonNegativeLong(usage.path("cache_creation"), "ephemeral_5m_input_tokens");
            long sum = (cw5m != null ? cw5m : 0L) + (cacheWrite1h != null ? cacheWrite1h : 0L);
            if (sum > 0L) {
                cacheWrite = sum;
            }
        }
        Long thinking = optionalNonNegativeLong(usage.path("output_tokens_details"), "thinking_tokens");

        String cwd = textOrNull(root, "cwd");
        String project = resolveProject(cwd, ref.file());
        String gitBranch = textOrNull(root, "gitBranch");
        String sessionId = firstNonBlank(textOrNull(root, "sessionId"), stripJsonlExtension(ref.file()));
        String requestModel = textOrNull(root, "requestedModel");
        boolean isSubagent = subagentByPath || root.path("isSidechain").asBoolean(false);

        UsageEvent event = new UsageEvent(
                eventId,
                ts,
                MODULE_ID,
                project,
                cwd,
                gitBranch,
                sessionId,
                model,
                requestModel,
                isSubagent,
                inputUncached,
                cacheRead,
                cacheWrite,
                cacheWrite1h,
                output,
                thinking,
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

    static boolean isSubagentPath(Path file) {
        if (file == null) {
            return false;
        }
        for (Path part : file) {
            if ("subagents".equals(part.toString())) {
                return true;
            }
        }
        return false;
    }

    static String resolveProject(String cwd, Path file) {
        if (cwd != null && !cwd.isBlank()) {
            String normalized = cwd.endsWith("/") && cwd.length() > 1
                    ? cwd.substring(0, cwd.length() - 1)
                    : cwd;
            int idx = normalized.lastIndexOf('/');
            String tail = idx >= 0 ? normalized.substring(idx + 1) : normalized;
            if (!tail.isBlank()) {
                return tail;
            }
        }
        if (file == null) {
            return null;
        }
        Path parent = file.getParent();
        if (parent != null && parent.getFileName() != null && "subagents".equals(parent.getFileName().toString())) {
            // ~/.claude/projects/<encoded-project>/<session>/subagents/<file>.jsonl
            Path sessionDir = parent.getParent();
            parent = sessionDir != null ? sessionDir.getParent() : null;
        }
        if (parent == null || parent.getFileName() == null) {
            return null;
        }
        return decodeEncodedProjectDir(parent.getFileName().toString());
    }

    static String decodeEncodedProjectDir(String dirName) {
        if (dirName == null || dirName.isBlank()) {
            return null;
        }
        String trimmed = dirName;
        while (trimmed.endsWith("-") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.startsWith("-")) {
            int lastDash = trimmed.lastIndexOf('-');
            if (lastDash >= 0 && lastDash < trimmed.length() - 1) {
                return trimmed.substring(lastDash + 1);
            }
        }
        return trimmed;
    }

    private static String stripJsonlExtension(Path file) {
        if (file == null || file.getFileName() == null) {
            return "unknown";
        }
        String name = file.getFileName().toString();
        return name.endsWith(".jsonl") ? name.substring(0, name.length() - 6) : name;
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

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return (b != null && !b.isBlank()) ? b : null;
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

    private static Long optionalNonNegativeLong(JsonNode obj, String field) {
        if (obj == null || !obj.isObject()) {
            return null;
        }
        JsonNode val = obj.get(field);
        if (val == null || val.isNull() || !val.isIntegralNumber()) {
            return null;
        }
        long n = val.asLong();
        return n >= 0L ? n : null;
    }
}
