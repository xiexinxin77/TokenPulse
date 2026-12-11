package dev.tokenpulse.app;

import dev.tokenpulse.config.TokenPulseProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Runtime state shared with the native macOS shell when running in app mode: the per-launch access token
 * and whether the main window is currently open (foreground) or closed (background).
 */
@Component
public class AppSession {

    public static final String TOKEN_HEADER = "X-TokenPulse-Token";
    public static final String TOKEN_COOKIE = "tp_token";

    private static final Logger log = LoggerFactory.getLogger(AppSession.class);

    private final boolean enabled;
    private final String token;
    private final ApplicationEventPublisher events;
    private volatile boolean foreground = true;

    public AppSession(TokenPulseProperties properties, ApplicationEventPublisher events) {
        this.enabled = properties.getTokenpulse().getApp().isEnabled();
        this.token = enabled ? newToken() : null;
        this.events = events;
    }

    static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Per-launch token, or null when app mode is off. */
    public String token() {
        return token;
    }

    /** Constant-time comparison against the launch token. Always false when app mode is off. */
    public boolean tokenMatches(String candidate) {
        if (token == null || candidate == null) {
            return false;
        }
        return MessageDigest.isEqual(
                token.getBytes(StandardCharsets.US_ASCII),
                candidate.trim().getBytes(StandardCharsets.US_ASCII));
    }

    public boolean isForeground() {
        return foreground;
    }

    /**
     * Records whether the app window is open. Moving to the background asks the JVM to collect garbage so a
     * small-heap SerialGC configuration can hand unused heap back to the OS.
     */
    public void setForeground(boolean value) {
        boolean changed = this.foreground != value;
        this.foreground = value;
        if (!changed) {
            return;
        }
        log.info("App moved to {}", value ? "foreground" : "background");
        events.publishEvent(new AppForegroundChangedEvent(value));
        if (!value) {
            System.gc();
        }
    }

    public record AppForegroundChangedEvent(boolean foreground) {
    }
}
