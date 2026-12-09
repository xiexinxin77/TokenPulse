package dev.tokenpulse.ingest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;

public record FileMeta(long size, Instant mtime, String fileKey) {

    public static FileMeta read(Path file) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
        Object key = attrs.fileKey();
        return new FileMeta(
                attrs.size(),
                attrs.lastModifiedTime().toInstant(),
                key != null ? key.toString() : null
        );
    }
}
