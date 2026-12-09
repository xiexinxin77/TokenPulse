package dev.tokenpulse.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.luben.zstd.ZstdInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads a single raw log line on demand from disk (plain {@code .jsonl} or {@code .jsonl.zst})
 * and masks sensitive conversation body fields by default (Section 10 & 13).
 */
@Component
public class RawLineReader {

    private static final int MAX_LINE_BYTES = 4 * 1024 * 1024;
    private static final Set<String> SENSITIVE_FIELDS = Set.of(
            "content", "thinking", "text", "input", "output_text",
            "prompt", "response", "tool_result", "signature", "reasoning"
    );

    private final ObjectMapper objectMapper;

    public RawLineReader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String readLine(String filePath, String fileKind, long byteOffset, int lineLen, boolean reveal)
            throws IOException {
        if (filePath == null || filePath.isBlank() || "sqlite".equalsIgnoreCase(fileKind)) {
            throw new ResponseStatusException(HttpStatus.GONE, "Raw log line is not available for this source");
        }
        Path path = Path.of(filePath);
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.GONE, "Source log file no longer exists on disk");
        }
        if (byteOffset < 0 || lineLen <= 0) {
            throw new ResponseStatusException(HttpStatus.GONE, "Invalid byte offset for raw log line");
        }
        int clampedLen = Math.min(lineLen, MAX_LINE_BYTES);
        byte[] rawBytes = "zst".equalsIgnoreCase(fileKind)
                ? readFromZst(path, byteOffset, clampedLen)
                : readFromPlain(path, byteOffset, clampedLen);

        String rawLine = new String(rawBytes, StandardCharsets.UTF_8);
        return reveal ? rawLine : maskSensitiveFields(rawLine);
    }

    private static byte[] readFromPlain(Path path, long offset, int length) throws IOException {
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            if (offset >= ch.size()) {
                throw new ResponseStatusException(HttpStatus.GONE, "Source file was truncated before recorded offset");
            }
            int actualLen = (int) Math.min(length, ch.size() - offset);
            ByteBuffer buf = ByteBuffer.allocate(actualLen);
            ch.position(offset);
            while (buf.hasRemaining()) {
                int read = ch.read(buf);
                if (read < 0) {
                    break;
                }
            }
            return buf.array();
        }
    }

    private static byte[] readFromZst(Path path, long offset, int length) throws IOException {
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(path, StandardOpenOption.READ));
             ZstdInputStream zst = new ZstdInputStream(raw)) {
            skipFully(zst, offset);
            byte[] buf = new byte[length];
            int total = 0;
            while (total < length) {
                int read = zst.read(buf, total, length - total);
                if (read < 0) {
                    break;
                }
                total += read;
            }
            if (total == 0) {
                throw new ResponseStatusException(HttpStatus.GONE, "Archive ended before recorded offset");
            }
            if (total < length) {
                byte[] trimmed = new byte[total];
                System.arraycopy(buf, 0, trimmed, 0, total);
                return trimmed;
            }
            return buf;
        }
    }

    private static void skipFully(InputStream in, long toSkip) throws IOException {
        long remaining = toSkip;
        byte[] scratch = new byte[8192];
        while (remaining > 0) {
            int n = in.read(scratch, 0, (int) Math.min(scratch.length, remaining));
            if (n < 0) {
                throw new ResponseStatusException(HttpStatus.GONE, "Archive ended before recorded offset");
            }
            remaining -= n;
        }
    }

    String maskSensitiveFields(String rawLine) {
        try {
            JsonNode tree = objectMapper.readTree(rawLine);
            maskNode(tree);
            return objectMapper.writeValueAsString(tree);
        } catch (IOException ex) {
            return "<已隐藏 " + rawLine.length() + " 字符>";
        }
    }

    private static void maskNode(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node instanceof ObjectNode obj) {
            Iterator<Map.Entry<String, JsonNode>> it = obj.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                String key = entry.getKey();
                JsonNode val = entry.getValue();
                if (val == null || val.isNull()) {
                    continue;
                }
                if (SENSITIVE_FIELDS.contains(key.toLowerCase(Locale.ROOT))) {
                    int len = val.isTextual() ? val.asText().length() : val.toString().length();
                    obj.put(key, "<已隐藏 " + len + " 字符>");
                } else {
                    maskNode(val);
                }
            }
        } else if (node instanceof ArrayNode arr) {
            for (JsonNode child : arr) {
                maskNode(child);
            }
        }
    }
}
