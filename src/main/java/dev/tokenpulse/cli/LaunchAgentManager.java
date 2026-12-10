package dev.tokenpulse.cli;

import dev.tokenpulse.TokenPulseApplication;
import dev.tokenpulse.config.DataDirPermissions;
import dev.tokenpulse.config.SourceProperties;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

/**
 * Installs and uninstalls the macOS LaunchAgent plist at
 * {@code ~/Library/LaunchAgents/dev.tokenpulse.plist} (Section 14).
 */
public final class LaunchAgentManager {

    public static final String LABEL = "dev.tokenpulse";
    public static final String PLIST_NAME = LABEL + ".plist";

    private final Path plistPath;
    private final Path dataDir;
    private final Function<List<String>, Integer> commandRunner;

    public LaunchAgentManager(Path plistPath, Path dataDir, Function<List<String>, Integer> commandRunner) {
        this.plistPath = plistPath;
        this.dataDir = dataDir;
        this.commandRunner = commandRunner;
    }

    public static LaunchAgentManager forCurrentUser() {
        Path home = Path.of(System.getProperty("user.home"));
        Path plist = home.resolve("Library").resolve("LaunchAgents").resolve(PLIST_NAME);
        Path dataDir = SourceProperties.expandHome("~/.tokenpulse");
        return new LaunchAgentManager(plist, dataDir, LaunchAgentManager::execCommand);
    }

    /**
     * Handles {@code install-agent} or {@code uninstall-agent} CLI subcommands before Spring boots.
     * Returns {@code true} if a subcommand was executed (caller should exit without starting server).
     */
    public static boolean handleSubcommandIfPresent(String[] args) throws IOException {
        if (args == null || args.length == 0) {
            return false;
        }
        String cmd = args[0] == null ? "" : args[0].trim();
        if ("install-agent".equals(cmd) || "--install-agent".equals(cmd)) {
            Path jarOverride = parseJarOverride(args);
            Path jarPath = jarOverride != null ? jarOverride : resolveCurrentJarPath();
            Path javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toAbsolutePath().normalize();
            LaunchAgentManager manager = forCurrentUser();
            manager.install(javaBin, jarPath);
            return true;
        }
        if ("uninstall-agent".equals(cmd) || "--uninstall-agent".equals(cmd)) {
            LaunchAgentManager manager = forCurrentUser();
            manager.uninstall();
            return true;
        }
        return false;
    }

    public Path install(Path javaBin, Path jarPath) throws IOException {
        if (jarPath == null || !jarPath.toString().endsWith(".jar")) {
            throw new IllegalArgumentException(
                    "Unable to locate executable tokenpulse.jar. Pass --jar=/absolute/path/to/tokenpulse.jar");
        }
        Path normalizedJava = javaBin.toAbsolutePath().normalize();
        Path normalizedJar = jarPath.toAbsolutePath().normalize();
        DataDirPermissions.ensureDir700(dataDir);
        Files.createDirectories(plistPath.getParent());

        Path logPath = dataDir.resolve("launchd.log");
        String xml = renderPlistXml(normalizedJava, normalizedJar, logPath);
        Files.writeString(plistPath, xml, StandardCharsets.UTF_8);
        DataDirPermissions.ensureFile600(plistPath);

        String domain = "gui/" + resolveUid();
        commandRunner.apply(List.of("launchctl", "bootout", domain, plistPath.toString()));
        int exit = commandRunner.apply(List.of("launchctl", "bootstrap", domain, plistPath.toString()));

        System.out.println("Installed LaunchAgent plist: " + plistPath);
        if (exit == 0) {
            System.out.println("Loaded LaunchAgent (" + LABEL + ") via launchctl bootstrap.");
        } else {
            System.out.println("Plist written. Load manually if needed: launchctl bootstrap "
                    + domain + " " + plistPath);
        }
        return plistPath;
    }

    public boolean uninstall() throws IOException {
        String domain = "gui/" + resolveUid();
        if (Files.exists(plistPath)) {
            commandRunner.apply(List.of("launchctl", "bootout", domain, plistPath.toString()));
            Files.deleteIfExists(plistPath);
            System.out.println("Removed LaunchAgent plist: " + plistPath);
            return true;
        }
        System.out.println("LaunchAgent plist does not exist: " + plistPath);
        return false;
    }

    public static String renderPlistXml(Path javaBin, Path jarPath, Path logPath) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <dict>
                    <key>Label</key>
                    <string>%s</string>
                    <key>ProgramArguments</key>
                    <array>
                        <string>%s</string>
                        <string>-Xmx512m</string>
                        <string>-jar</string>
                        <string>%s</string>
                        <string>--tokenpulse.open-browser=false</string>
                    </array>
                    <key>RunAtLoad</key>
                    <true/>
                    <key>KeepAlive</key>
                    <dict>
                        <key>SuccessfulExit</key>
                        <false/>
                    </dict>
                    <key>StandardOutPath</key>
                    <string>%s</string>
                    <key>StandardErrorPath</key>
                    <string>%s</string>
                </dict>
                </plist>
                """.formatted(
                escapeXml(LABEL),
                escapeXml(javaBin.toString()),
                escapeXml(jarPath.toString()),
                escapeXml(logPath.toString()),
                escapeXml(logPath.toString()));
    }

    public static Path extractJarPathFromLocation(String rawLocation) {
        if (rawLocation == null || rawLocation.isBlank()) {
            return null;
        }
        String cleaned = rawLocation.trim();
        if (cleaned.startsWith("jar:")) {
            cleaned = cleaned.substring("jar:".length());
        }
        if (cleaned.startsWith("nested:")) {
            cleaned = "file://" + cleaned.substring("nested:".length());
        }
        int bang = cleaned.indexOf('!');
        if (bang > 0) {
            cleaned = cleaned.substring(0, bang);
        }
        try {
            Path p = cleaned.startsWith("file:") ? Path.of(URI.create(cleaned)) : Path.of(cleaned);
            return p.toAbsolutePath().normalize();
        } catch (Exception ex) {
            return null;
        }
    }

    private static Path resolveCurrentJarPath() {
        try {
            URL loc = TokenPulseApplication.class.getProtectionDomain().getCodeSource().getLocation();
            return loc == null ? null : extractJarPathFromLocation(loc.toString());
        } catch (Exception ex) {
            return null;
        }
    }

    private static Path parseJarOverride(String[] args) {
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            if (arg != null && arg.startsWith("--jar=")) {
                return Path.of(arg.substring("--jar=".length())).toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static String resolveUid() {
        try {
            Process p = new ProcessBuilder("id", "-u").start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (p.waitFor() == 0 && !out.isEmpty()) {
                return out;
            }
        } catch (Exception ignored) {
            // fallback below
        }
        return "501";
    }

    private static int execCommand(List<String> cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor();
        } catch (Exception ex) {
            return -1;
        }
    }

    private static String escapeXml(String text) {
        return text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
