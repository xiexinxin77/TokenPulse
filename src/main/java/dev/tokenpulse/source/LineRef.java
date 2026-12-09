package dev.tokenpulse.source;

import java.nio.file.Path;

public record LineRef(
        Path file,
        int fileId,
        long byteOffset,
        long lineNo,
        int lineLen
) {
}
