package dev.tokenpulse.config;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.Locale;
import java.util.TimeZone;

public class StartupEnvironmentValidator implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    private static final String LOOPBACK_ADDRESS = "127.0.0.1";

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        TimeZone.setDefault(TimeZone.getTimeZone(TokenPulseProperties.BEIJING_ZONE));
        assertMacOs(System.getProperty("os.name", ""));
        ConfigurableEnvironment env = event.getEnvironment();
        String address = env.getProperty("server.address", LOOPBACK_ADDRESS);
        assertLoopbackAddress(address);
    }

    public static void assertMacOs(String osName) {
        if (osName == null || !osName.toLowerCase(Locale.ROOT).contains("mac")) {
            throw new IllegalStateException("TokenPulse only supports macOS, current OS: " + osName);
        }
    }

    public static void assertLoopbackAddress(String address) {
        if (!LOOPBACK_ADDRESS.equals(address == null ? null : address.trim())) {
            throw new IllegalStateException(
                    "Refusing to start: server.address must be 127.0.0.1, got: " + address);
        }
    }
}
