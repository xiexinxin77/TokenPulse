package dev.tokenpulse.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class SourceProperties {

    private boolean enabled = false;
    private List<String> roots = new ArrayList<>();
    private String db;
    private int pollSeconds = 60;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getRoots() {
        return roots;
    }

    public void setRoots(List<String> roots) {
        this.roots = roots;
    }

    public List<Path> resolvedRoots() {
        return roots.stream().map(SourceProperties::expandHome).toList();
    }

    public String getDb() {
        return db;
    }

    public void setDb(String db) {
        this.db = db;
    }

    public Path resolvedDb() {
        return db == null || db.isBlank() ? null : expandHome(db);
    }

    public int getPollSeconds() {
        return pollSeconds;
    }

    public void setPollSeconds(int pollSeconds) {
        this.pollSeconds = pollSeconds;
    }

    public static Path expandHome(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("Path must not be blank");
        }
        String home = System.getProperty("user.home");
        if (rawPath.equals("~")) {
            return Path.of(home);
        }
        if (rawPath.startsWith("~/")) {
            return Path.of(home, rawPath.substring(2));
        }
        return Path.of(rawPath);
    }
}
