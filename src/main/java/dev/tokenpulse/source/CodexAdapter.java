package dev.tokenpulse.source;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.tokenpulse.config.SourceProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@Component
public class CodexAdapter implements SourceAdapter {

    public static final String MODULE_ID = "codex";

    private final ObjectMapper objectMapper;

    public CodexAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String moduleId() {
        return MODULE_ID;
    }

    @Override
    public List<SourceRoot> roots(SourceProperties properties) {
        return properties.resolvedRoots().stream()
                .map(root -> new SourceRoot(root, "**/*.jsonl{,.zst}"))
                .toList();
    }

    @Override
    public boolean accepts(Path file) {
        if (file == null || file.getFileName() == null) {
            return false;
        }
        String name = file.getFileName().toString();
        return !name.startsWith(".") && (name.endsWith(".jsonl") || name.endsWith(".jsonl.zst"));
    }

    @Override
    public String kind(Path file) {
        if (file != null && file.getFileName() != null
                && file.getFileName().toString().endsWith(".jsonl.zst")) {
            return "zst";
        }
        return "jsonl";
    }

    @Override
    public LineParser open(Path file, JsonNode savedState) {
        return new CodexLineParser(objectMapper, file, savedState);
    }

    private static final class CodexLineParser implements LineParser {

        private final ObjectMapper objectMapper;
        private final Path file;
        private String sessionId;
        private String model;
        private String cwd;
        private String gitBranch;
        private Long lastTotalTokens;

        CodexLineParser(ObjectMapper objectMapper, Path file, JsonNode savedState) {
            this.objectMapper = objectMapper;
            this.file = file;
            if (savedState != null && savedState.isObject()) {
                this.sessionId = textOrNull(savedState, "sessionId");
                this.model = textOrNull(savedState, "model");
                this.cwd = textOrNull(savedState, "cwd");
                this.gitBranch = textOrNull(savedState, "gitBranch");
                JsonNode lastTot = savedState.get("lastTotalTokens");
                if (lastTot != null && lastTot.isIntegralNumber()) {
                    this.lastTotalTokens = lastTot.asLong();
                }
            }
        }

        @Override
        public LineResult parse(String line, LineRef ref) {
            if (line == null || line.isBlank()) {
                return LineResult.skip();
            }
            String trimmed = line.trim();
            if (trimmed.charAt(0) != '{') {
                return LineResult.error("malformed_json", "line does not start with JSON object");
            }
            // Fast pre-filter: only parse lines that update session/turn state or carry token_count.
            if (!trimmed.contains("\"token_count\"")
                    && !trimmed.contains("\"session_meta\"")
                    && !trimmed.contains("\"turn_context\"")) {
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

            String type = textOrNull(root, "type");
            JsonNode payload = root.path("payload");
            if (!payload.isObject()) {
                return LineResult.skip();
            }

            if ("session_meta".equals(type)) {
                String id = firstNonBlank(textOrNull(payload, "id"), textOrNull(payload, "session_id"));
                if (id != null) {
                    this.sessionId = id;
                }
                String metaCwd = textOrNull(payload, "cwd");
                if (metaCwd != null) {
                    this.cwd = metaCwd;
                }
                JsonNode git = payload.path("git");
                if (git.isObject()) {
                    String branch = textOrNull(git, "branch");
                    if (branch != null) {
                        this.gitBranch = branch;
                    }
                }
                return LineResult.skip();
            }

            if ("turn_context".equals(type)) {
                String turnModel = textOrNull(payload, "model");
                if (turnModel != null) {
                    this.model = turnModel;
                }
                String turnCwd = textOrNull(payload, "cwd");
                if (turnCwd != null) {
                    this.cwd = turnCwd;
                }
                return LineResult.skip();
            }

            if (!"event_msg".equals(type) || !"token_count".equals(textOrNull(payload, "type"))) {
                return LineResult.skip();
            }

            JsonNode info = payload.path("info");
            if (!info.isObject()) {
                return LineResult.skip();
            }

            JsonNode totalUsage = info.path("total_token_usage");
            JsonNode lastUsage = info.path("last_token_usage");
            if (!totalUsage.isObject() || !lastUsage.isObject()) {
                return LineResult.error("schema_mismatch", "missing total_token_usage or last_token_usage");
            }

            Long cumTotal = nonNegativeLong(totalUsage, "total_tokens", true);
            if (cumTotal == null) {
                return LineResult.error("schema_mismatch", "missing or invalid total_token_usage.total_tokens");
            }

            // Spec Section 4: skip duplicate snapshots where cumulative total_tokens has not advanced.
            if (lastTotalTokens != null && lastTotalTokens.longValue() == cumTotal.longValue()) {
                return LineResult.skip();
            }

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

            String effectiveSessionId = firstNonBlank(this.sessionId, stripCodexExtension(this.file));
            String effectiveModel = firstNonBlank(this.model, textOrNull(info, "model"));
            if (effectiveModel == null) {
                return LineResult.error("schema_mismatch", "missing model from turn_context");
            }

            Long rawInput = nonNegativeLong(lastUsage, "input_tokens", true);
            Long rawOutput = nonNegativeLong(lastUsage, "output_tokens", true);
            Long cachedInput = nonNegativeLong(lastUsage, "cached_input_tokens", false);
            Long cacheWrite = nonNegativeLong(lastUsage, "cache_write_input_tokens", false);
            if (rawInput == null || rawOutput == null || cachedInput == null || cacheWrite == null) {
                return LineResult.error("schema_mismatch", "missing or invalid token counts in last_token_usage");
            }

            long inputUncached = Math.max(0L, rawInput - cachedInput);
            Long reasoning = optionalNonNegativeLong(lastUsage, "reasoning_output_tokens");
            boolean includesReasoning = !info.has("last_usage_includes_reasoning")
                    || info.path("last_usage_includes_reasoning").isNull()
                    || info.path("last_usage_includes_reasoning").asBoolean(true);
            long output = (!includesReasoning && reasoning != null) ? (rawOutput + reasoning) : rawOutput;

            this.lastTotalTokens = cumTotal;

            String eventId = "codex:" + effectiveSessionId + ":" + cumTotal;
            String project = lastSegment(this.cwd);

            UsageEvent event = new UsageEvent(
                    eventId,
                    ts,
                    MODULE_ID,
                    project,
                    this.cwd,
                    this.gitBranch,
                    effectiveSessionId,
                    effectiveModel,
                    null,
                    false,
                    inputUncached,
                    cachedInput,
                    cacheWrite,
                    null,
                    output,
                    reasoning,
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

        @Override
        public JsonNode state() {
            ObjectNode node = objectMapper.createObjectNode();
            if (sessionId != null) {
                node.put("sessionId", sessionId);
            }
            if (model != null) {
                node.put("model", model);
            }
            if (cwd != null) {
                node.put("cwd", cwd);
            }
            if (gitBranch != null) {
                node.put("gitBranch", gitBranch);
            }
            if (lastTotalTokens != null) {
                node.put("lastTotalTokens", lastTotalTokens);
            }
            return node;
        }
    }

    private static String lastSegment(String cwd) {
        if (cwd == null || cwd.isBlank()) {
            return null;
        }
        String normalized = cwd.endsWith("/") && cwd.length() > 1 ? cwd.substring(0, cwd.length() - 1) : cwd;
        int idx = normalized.lastIndexOf('/');
        String tail = idx >= 0 ? normalized.substring(idx + 1) : normalized;
        return tail.isBlank() ? null : tail;
    }

    private static String stripCodexExtension(Path file) {
        if (file == null || file.getFileName() == null) {
            return "unknown";
        }
        String name = file.getFileName().toString();
        if (name.endsWith(".jsonl.zst")) {
            return name.substring(0, name.length() - ".jsonl.zst".length());
        }
        if (name.endsWith(".jsonl")) {
            return name.substring(0, name.length() - ".jsonl".length());
        }
        return name;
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
