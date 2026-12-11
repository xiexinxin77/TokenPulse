package dev.tokenpulse.ingest;

import dev.tokenpulse.app.AppSession;
import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.live.SseHub;
import dev.tokenpulse.source.SourceAdapter;
import dev.tokenpulse.source.SourceRoot;
import dev.tokenpulse.store.SourceFileRepository;
import dev.tokenpulse.store.SourceFileState;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Component
public class ReconcileScanner {

    private static final Logger log = LoggerFactory.getLogger(ReconcileScanner.class);

    private final List<SourceAdapter> adapters;
    private final TokenPulseProperties properties;
    private final SourceFileRepository sourceFileRepository;
    private final FileIngestRunner ingestRunner;
    private final FileWatcher fileWatcher;
    private final SseHub sseHub;
    private final ScheduledExecutorService scheduler;
    private final AppSession appSession;
    private final Object scheduleLock = new Object();
    private ScheduledFuture<?> next;
    private long generation;
    private volatile boolean started;

    public ReconcileScanner(
            List<SourceAdapter> adapters,
            TokenPulseProperties properties,
            SourceFileRepository sourceFileRepository,
            FileIngestRunner ingestRunner,
            FileWatcher fileWatcher,
            SseHub sseHub,
            AppSession appSession) {
        this.adapters = adapters;
        this.properties = properties;
        this.sourceFileRepository = sourceFileRepository;
        this.ingestRunner = ingestRunner;
        this.fileWatcher = fileWatcher;
        this.sseHub = sseHub;
        this.appSession = appSession;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-reconcile");
            t.setDaemon(true);
            return t;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!properties.getIngest().isEnabled()) {
            log.info("Ingest pipeline is disabled by configuration.");
            return;
        }
        started = true;
        scheduleNext(0L);
    }

    /**
     * Opening the app window triggers an immediate scan; closing it stretches the interval on the next run.
     */
    @EventListener
    public void onForegroundChanged(AppSession.AppForegroundChangedEvent event) {
        if (started && event.foreground()) {
            scheduleNext(0L);
        }
    }

    /** Seconds between scans: the normal interval in the foreground, the longer one in the background. */
    long currentIntervalSeconds() {
        int seconds = appSession.isForeground()
                ? properties.getIngest().getReconcileSeconds()
                : properties.getTokenpulse().getApp().getBackgroundReconcileSeconds();
        return Math.max(5L, seconds);
    }

    private void scheduleNext(long delaySeconds) {
        synchronized (scheduleLock) {
            if (scheduler.isShutdown()) {
                return;
            }
            if (next != null) {
                next.cancel(false);
            }
            long gen = ++generation;
            next = scheduler.schedule(() -> runAndReschedule(gen), delaySeconds, TimeUnit.SECONDS);
        }
    }

    private void runAndReschedule(long gen) {
        try {
            reconcileNow();
        } catch (Exception ex) {
            log.warn("Reconcile scan encountered an error: {}", ex.getMessage());
        } finally {
            boolean stillCurrent;
            synchronized (scheduleLock) {
                stillCurrent = gen == generation;
            }
            // A newer run was scheduled while this one was scanning (e.g. the window opened): keep that one.
            if (stillCurrent) {
                scheduleNext(currentIntervalSeconds());
            }
        }
    }

    /**
     * Scans all enabled adapter roots, updates watcher roots, submits changed/new files (newest mtime first),
     * and marks disappeared tracked files as missing.
     */
    public void reconcileNow() {
        Map<Path, List<SourceAdapter>> rootMap = new LinkedHashMap<>();
        List<DiscoveredFile> discovered = new ArrayList<>();
        Map<String, Set<String>> seenPathsByModule = new LinkedHashMap<>();

        for (SourceAdapter adapter : adapters) {
            SourceProperties sourceProps = properties.getSources().get(adapter.moduleId());
            if (sourceProps == null || !sourceProps.isEnabled()) {
                continue;
            }
            Set<String> seenForModule = seenPathsByModule.computeIfAbsent(adapter.moduleId(), k -> new HashSet<>());
            for (SourceRoot root : adapter.roots(sourceProps)) {
                Path rootDir = root.rootDir().toAbsolutePath().normalize();
                rootMap.computeIfAbsent(rootDir, k -> new ArrayList<>()).add(adapter);
                if (!Files.isDirectory(rootDir)) {
                    continue;
                }
                walkRoot(adapter, rootDir, discovered, seenForModule);
            }
        }

        // Attach watcher to all currently existing roots (including newly appeared ones).
        fileWatcher.ensureWatching(rootMap);

        // Sort newest mtime first so recent days appear earliest during initial backfill (Section 6).
        discovered.sort(Comparator.comparing(DiscoveredFile::mtime).reversed());
        if (!discovered.isEmpty()) {
            sseHub.publishSourceStatus(Map.of(
                    "phase", "reconciling",
                    "discoveredFiles", discovered.size()));
        }
        for (DiscoveredFile df : discovered) {
            ingestRunner.submit(df.adapter(), df.path());
        }

        // Mark files tracked in DuckDB that disappeared from disk as missing.
        for (Map.Entry<String, Set<String>> entry : seenPathsByModule.entrySet()) {
            String module = entry.getKey();
            Set<String> presentPaths = entry.getValue();
            try {
                for (SourceFileState tracked : sourceFileRepository.findByModule(module)) {
                    if (!"missing".equals(tracked.status()) && !presentPaths.contains(tracked.path())) {
                        ingestRunner.markMissing(tracked.path());
                    }
                }
            } catch (SQLException ex) {
                log.warn("Failed checking missing files for module {}: {}", module, ex.getMessage());
            }
        }
    }

    private void walkRoot(
            SourceAdapter adapter,
            Path rootDir,
            List<DiscoveredFile> discovered,
            Set<String> seenPaths) {
        try {
            Files.walkFileTree(rootDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && adapter.accepts(file)) {
                        Path normalized = file.toAbsolutePath().normalize();
                        seenPaths.add(normalized.toString());
                        discovered.add(new DiscoveredFile(
                                adapter,
                                normalized,
                                attrs.lastModifiedTime().toInstant()));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    log.debug("Skipping unreadable path {}: {}", file, exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            log.warn("Failed scanning root {}: {}", rootDir, ex.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }

    private record DiscoveredFile(SourceAdapter adapter, Path path, Instant mtime) {
    }
}
