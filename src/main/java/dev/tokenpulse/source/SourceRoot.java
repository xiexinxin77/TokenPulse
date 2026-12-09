package dev.tokenpulse.source;

import java.nio.file.Path;

public record SourceRoot(Path rootDir, String glob) {
}
