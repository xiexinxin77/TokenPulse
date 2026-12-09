package dev.tokenpulse.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

public final class DataDirPermissions {

    private static final Set<PosixFilePermission> DIR_700 = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_600 = PosixFilePermissions.fromString("rw-------");

    private DataDirPermissions() {
    }

    public static void ensureDir700(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.setPosixFilePermissions(dir, DIR_700);
    }

    public static void ensureFile600(Path file) throws IOException {
        if (Files.exists(file)) {
            Files.setPosixFilePermissions(file, FILE_600);
        }
    }
}
