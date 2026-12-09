package dev.tokenpulse.source;

import com.fasterxml.jackson.databind.JsonNode;

public interface LineParser {

    LineResult parse(String line, LineRef ref);

    /**
     * Stateful parser checkpoint to persist alongside file offset, or null if stateless.
     */
    default JsonNode state() {
        return null;
    }
}
