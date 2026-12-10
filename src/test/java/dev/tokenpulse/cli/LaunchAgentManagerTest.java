package dev.tokenpulse.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LaunchAgentManagerTest {

    @TempDir
    Path tempDir;

    @Test
    void installsAndUninstallsLaunchAgentPlistSafely() throws Exception {
        Path plist = tempDir.resolve("Library/LaunchAgents/dev.tokenpulse.plist");
        Path dataDir = tempDir.resolve(".tokenpulse");
        List<List<String>> recordedCommands = new ArrayList<>();

        LaunchAgentManager manager = new LaunchAgentManager(plist, dataDir, cmd -> {
            recordedCommands.add(cmd);
            return 0;
        });

        Path jar = tempDir.resolve("apps/Token & Pulse/tokenpulse.jar");
        Path javaBin = Path.of("/opt/homebrew/bin/java");

        manager.install(javaBin, jar);
        assertThat(plist).isRegularFile();

        String xml = Files.readString(plist);
        assertThat(xml).contains("<string>dev.tokenpulse</string>");
        assertThat(xml).contains("<string>-Xmx512m</string>");
        assertThat(xml).contains("Token &amp; Pulse/tokenpulse.jar");
        assertThat(xml).contains("--tokenpulse.open-browser=false");
        assertThat(recordedCommands).anyMatch(c -> c.contains("bootstrap"));

        assertThat(manager.uninstall()).isTrue();
        assertThat(plist).doesNotExist();
        assertThat(manager.uninstall()).isFalse();
    }

    @Test
    void extractsJarPathFromSpringBootNestedAndJarUrls() {
        Path fromJar = LaunchAgentManager.extractJarPathFromLocation(
                "jar:file:/Users/cherry/TokenPulse/target/tokenpulse.jar!/BOOT-INF/classes!/");
        assertThat(fromJar).isEqualTo(Path.of("/Users/cherry/TokenPulse/target/tokenpulse.jar"));

        Path fromNested = LaunchAgentManager.extractJarPathFromLocation(
                "nested:/Users/cherry/TokenPulse/target/tokenpulse.jar/!BOOT-INF/classes/!");
        assertThat(fromNested).isEqualTo(Path.of("/Users/cherry/TokenPulse/target/tokenpulse.jar"));
    }
}
