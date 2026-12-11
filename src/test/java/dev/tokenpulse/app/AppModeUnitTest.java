package dev.tokenpulse.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.config.TokenPulseProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AppModeUnitTest {

    private static TokenPulseProperties appModeProps(Path dataDir) {
        TokenPulseProperties props = new TokenPulseProperties();
        props.getTokenpulse().setDataDir(dataDir.toAbsolutePath().toString());
        props.getTokenpulse().getApp().setEnabled(true);
        return props;
    }

    @Test
    void tokenIsGeneratedOnlyInAppModeAndComparedExactly(@TempDir Path dir) {
        AppSession off = new AppSession(new TokenPulseProperties(), e -> { });
        assertThat(off.isEnabled()).isFalse();
        assertThat(off.token()).isNull();
        assertThat(off.tokenMatches("anything")).isFalse();

        AppSession on = new AppSession(appModeProps(dir), e -> { });
        assertThat(on.token()).hasSize(64).matches("[0-9a-f]+");
        assertThat(on.tokenMatches(on.token())).isTrue();
        assertThat(on.tokenMatches(" " + on.token() + " ")).isTrue();
        assertThat(on.tokenMatches(on.token().substring(1))).isFalse();
        assertThat(on.tokenMatches(null)).isFalse();
        assertThat(new AppSession(appModeProps(dir), e -> { }).token()).isNotEqualTo(on.token());
    }

    @Test
    void appModeNeverOpensTheBrowser(@TempDir Path dir) {
        TokenPulseProperties props = appModeProps(dir);
        props.getTokenpulse().setOpenBrowser(true);
        assertThat(props.getTokenpulse().shouldOpenBrowser()).isFalse();
        props.getTokenpulse().getApp().setEnabled(false);
        assertThat(props.getTokenpulse().shouldOpenBrowser()).isTrue();
    }

    @Test
    void foregroundChangesPublishOneEventPerTransition(@TempDir Path dir) {
        List<Object> events = new ArrayList<>();
        AppSession session = new AppSession(appModeProps(dir), events::add);
        assertThat(session.isForeground()).isTrue();
        session.setForeground(true);
        assertThat(events).isEmpty();
        session.setForeground(false);
        session.setForeground(false);
        session.setForeground(true);
        assertThat(events).containsExactly(
                new AppSession.AppForegroundChangedEvent(false),
                new AppSession.AppForegroundChangedEvent(true));
    }

    @Test
    void handshakeFileHoldsPortTokenAndPidWithOwnerOnlyPermissions(@TempDir Path dir) throws Exception {
        Path dataDir = dir.resolve("data");
        TokenPulseProperties props = appModeProps(dataDir);
        AppSession session = new AppSession(props, e -> { });
        ObjectMapper mapper = new ObjectMapper();
        AppHandshakeFile file = new AppHandshakeFile(props, session, mapper);

        Path written = file.write(dataDir, 51234, session.token(), 4321L);

        JsonNode json = mapper.readTree(Files.readString(written));
        assertThat(json.get("port").asInt()).isEqualTo(51234);
        assertThat(json.get("pid").asLong()).isEqualTo(4321L);
        assertThat(json.get("token").asText()).isEqualTo(session.token());
        assertThat(json.hasNonNull("startedAt")).isTrue();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(written))).isEqualTo("rw-------");
        assertThat(Files.exists(dataDir.resolve("app.json.tmp"))).isFalse();
    }

    @Test
    void portFallbackOnlyKicksInForAppModeWhenPortIsTaken() throws Exception {
        try (ServerSocket busy = new ServerSocket()) {
            busy.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            int taken = busy.getLocalPort();
            assertThat(PortFallbackListener.isPortFree(taken)).isFalse();

            MockEnvironment normal = new MockEnvironment().withProperty("server.port", Integer.toString(taken));
            PortFallbackListener.apply(normal);
            assertThat(normal.getProperty("server.port", Integer.class)).isEqualTo(taken);

            MockEnvironment app = new MockEnvironment()
                    .withProperty("server.port", Integer.toString(taken))
                    .withProperty("tokenpulse.app.enabled", "true");
            PortFallbackListener.apply(app);
            assertThat(app.getProperty("server.port", Integer.class)).isZero();

            MockEnvironment noFallback = new MockEnvironment()
                    .withProperty("server.port", Integer.toString(taken))
                    .withProperty("tokenpulse.app.enabled", "true")
                    .withProperty("tokenpulse.app.port-fallback", "false");
            PortFallbackListener.apply(noFallback);
            assertThat(noFallback.getProperty("server.port", Integer.class)).isEqualTo(taken);
        }
    }

    @Test
    void portIsKeptWhenFree() throws Exception {
        int free;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            free = probe.getLocalPort();
        }
        MockEnvironment app = new MockEnvironment()
                .withProperty("server.port", Integer.toString(free))
                .withProperty("tokenpulse.app.enabled", "true");
        PortFallbackListener.apply(app);
        assertThat(app.getProperty("server.port", Integer.class)).isEqualTo(free);
    }

    @Test
    void watchdogDetectsMissingParent(@TempDir Path dir) {
        ParentWatchdog alive = new ParentWatchdog(appModeProps(dir), pid -> true);
        ParentWatchdog gone = new ParentWatchdog(appModeProps(dir), pid -> false);
        assertThat(alive.parentGone(42L)).isFalse();
        assertThat(gone.parentGone(42L)).isTrue();

        ParentWatchdog real = new ParentWatchdog(appModeProps(dir));
        assertThat(real.parentGone(ProcessHandle.current().pid())).isFalse();
        assertThat(real.parentGone(Long.MAX_VALUE)).isTrue();
    }
}
