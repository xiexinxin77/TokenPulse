package dev.tokenpulse.app;

import dev.tokenpulse.config.TokenPulseProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;

/**
 * Exits the backend when the native shell that launched it is gone, so a crashed or force-quit app never
 * leaves an orphan JVM holding the DuckDB file and the port.
 */
@Component
public class ParentWatchdog {

    private static final Logger log = LoggerFactory.getLogger(ParentWatchdog.class);

    private final TokenPulseProperties properties;
    private final ScheduledExecutorService scheduler;
    private final LongPredicate isAlive;

    @Autowired
    public ParentWatchdog(TokenPulseProperties properties) {
        this(properties, pid -> ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    ParentWatchdog(TokenPulseProperties properties, LongPredicate isAlive) {
        this.properties = properties;
        this.isAlive = isAlive;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-parent-watchdog");
            t.setDaemon(true);
            return t;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady(ApplicationReadyEvent event) {
        TokenPulseProperties.AppProperties app = properties.getTokenpulse().getApp();
        long parentPid = app.getParentPid();
        if (!app.isEnabled() || parentPid <= 0) {
            return;
        }
        ConfigurableApplicationContext context = event.getApplicationContext();
        long period = Math.max(1, app.getParentCheckSeconds());
        scheduler.scheduleWithFixedDelay(() -> {
            if (parentGone(parentPid)) {
                log.info("Parent process {} is gone; shutting down.", parentPid);
                scheduler.shutdown();
                System.exit(SpringApplication.exit(context, () -> 0));
            }
        }, period, period, TimeUnit.SECONDS);
        log.info("Watching parent process {}", parentPid);
    }

    boolean parentGone(long parentPid) {
        return !isAlive.test(parentPid);
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }
}
