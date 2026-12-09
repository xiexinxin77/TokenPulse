package dev.tokenpulse.web;

import dev.tokenpulse.config.SingleInstanceLock;
import dev.tokenpulse.config.StartupEnvironmentValidator;
import dev.tokenpulse.config.TokenPulseProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StartupGuardsTest {

    @Test
    void allowsOnlyMacOsAndLoopbackAddress() {
        assertThatCode(() -> StartupEnvironmentValidator.assertMacOs("Mac OS X")).doesNotThrowAnyException();
        assertThatThrownBy(() -> StartupEnvironmentValidator.assertMacOs("Linux"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> StartupEnvironmentValidator.assertMacOs("Windows 11"))
                .isInstanceOf(IllegalStateException.class);

        assertThatCode(() -> StartupEnvironmentValidator.assertLoopbackAddress("127.0.0.1"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> StartupEnvironmentValidator.assertLoopbackAddress("0.0.0.0"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> StartupEnvironmentValidator.assertLoopbackAddress("192.168.1.2"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validatesHostAndOriginStrictlyAgainstBoundPort() {
        assertThat(LocalOnlyFilter.isValidLocalHost("127.0.0.1:7788", 7788)).isTrue();
        assertThat(LocalOnlyFilter.isValidLocalHost("localhost:7788", 7788)).isTrue();
        assertThat(LocalOnlyFilter.isValidLocalHost("LOCALHOST:7788", 7788)).isTrue();

        assertThat(LocalOnlyFilter.isValidLocalHost("127.0.0.1:9999", 7788)).isFalse();
        assertThat(LocalOnlyFilter.isValidLocalHost("localhost", 7788)).isFalse();
        assertThat(LocalOnlyFilter.isValidLocalHost("127.0.0.1.evil.com:7788", 7788)).isFalse();
        assertThat(LocalOnlyFilter.isValidLocalHost("evil.com:7788", 7788)).isFalse();
        assertThat(LocalOnlyFilter.isValidLocalHost("", 7788)).isFalse();

        assertThat(LocalOnlyFilter.isValidLocalOrigin("http://127.0.0.1:7788", 7788)).isTrue();
        assertThat(LocalOnlyFilter.isValidLocalOrigin("http://localhost:7788", 7788)).isTrue();
        assertThat(LocalOnlyFilter.isValidLocalOrigin("https://127.0.0.1:7788", 7788)).isFalse();
        assertThat(LocalOnlyFilter.isValidLocalOrigin("http://localhost:5173", 7788)).isFalse();
        assertThat(LocalOnlyFilter.isValidLocalOrigin("null", 7788)).isFalse();
    }

    @Test
    void singleInstanceLockRejectsSecondAcquire(@TempDir Path tempDir) throws Exception {
        TokenPulseProperties props = new TokenPulseProperties();
        props.getTokenpulse().setDataDir(tempDir.toAbsolutePath().toString());
        props.getTokenpulse().setOpenBrowser(false);
        props.getTokenpulse().setSingleInstanceLock(true);
        MockEnvironment env = new MockEnvironment().withProperty("server.port", "7788");

        SingleInstanceLock first = new SingleInstanceLock(props, env);
        try {
            assertThatThrownBy(() -> new SingleInstanceLock(props, env))
                    .isInstanceOf(SingleInstanceLock.AlreadyRunningException.class);
        } finally {
            first.release();
        }
    }
}
