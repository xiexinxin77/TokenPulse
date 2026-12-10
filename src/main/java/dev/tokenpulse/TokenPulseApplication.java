package dev.tokenpulse;

import dev.tokenpulse.cli.LaunchAgentManager;
import dev.tokenpulse.config.SingleInstanceLock;
import dev.tokenpulse.config.StartupEnvironmentValidator;
import dev.tokenpulse.config.TokenPulseProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import java.io.IOException;
import java.util.TimeZone;

@SpringBootApplication
@EnableConfigurationProperties(TokenPulseProperties.class)
public class TokenPulseApplication {

    public static void main(String[] args) throws IOException {
        TimeZone.setDefault(TimeZone.getTimeZone(TokenPulseProperties.BEIJING_ZONE));
        StartupEnvironmentValidator.assertMacOs(System.getProperty("os.name", ""));
        if (LaunchAgentManager.handleSubcommandIfPresent(args)) {
            return;
        }

        SpringApplication app = new SpringApplication(TokenPulseApplication.class);
        try {
            app.run(args);
        } catch (RuntimeException ex) {
            if (isAlreadyRunning(ex)) {
                // Existing instance is already running and browser was opened.
                System.exit(0);
            }
            throw ex;
        }
    }

    private static boolean isAlreadyRunning(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof SingleInstanceLock.AlreadyRunningException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
