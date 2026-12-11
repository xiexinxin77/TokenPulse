package dev.tokenpulse.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

@Component
public class SingleInstanceLock {

    private static final Logger log = LoggerFactory.getLogger(SingleInstanceLock.class);

    private final FileChannel channel;
    private final FileLock lock;

    public SingleInstanceLock(TokenPulseProperties properties, Environment environment) throws IOException {
        Path dataDir = properties.resolveDataDir();
        DataDirPermissions.ensureDir700(dataDir);
        DataDirPermissions.ensureFile600(dataDir.resolve("config.yml"));

        if (!properties.getTokenpulse().isSingleInstanceLock()) {
            this.channel = null;
            this.lock = null;
            return;
        }

        Path lockFile = dataDir.resolve(".lock");
        FileChannel ch = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        DataDirPermissions.ensureFile600(lockFile);

        FileLock acquired = tryAcquire(ch);
        if (acquired == null) {
            ch.close();
            int port = environment.getProperty("server.port", Integer.class, 7788);
            log.info("TokenPulse is already running (lock held on {}); exiting.", lockFile);
            if (properties.getTokenpulse().shouldOpenBrowser()) {
                BrowserLauncher.openLocalUrl(port);
            }
            throw new AlreadyRunningException("Another TokenPulse instance holds " + lockFile);
        }

        this.channel = ch;
        this.lock = acquired;
    }

    private static FileLock tryAcquire(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException ex) {
            return null;
        }
    }

    @PreDestroy
    public void release() {
        if (lock != null && lock.isValid()) {
            try {
                lock.release();
            } catch (IOException ex) {
                log.warn("Failed to release instance lock: {}", ex.getMessage());
            }
        }
        if (channel != null && channel.isOpen()) {
            try {
                channel.close();
            } catch (IOException ex) {
                log.warn("Failed to close lock channel: {}", ex.getMessage());
            }
        }
    }

    public static class AlreadyRunningException extends RuntimeException {
        public AlreadyRunningException(String message) {
            super(message);
        }
    }
}
