package dev.tokenpulse.source;

import com.fasterxml.jackson.databind.JsonNode;
import dev.tokenpulse.config.SourceProperties;

import java.nio.file.Path;
import java.util.List;

public interface SourceAdapter {

    String moduleId();

    List<SourceRoot> roots(SourceProperties properties);

    boolean accepts(Path file);

    default String kind(Path file) {
        return "jsonl";
    }

    LineParser open(Path file, JsonNode savedState);
}
