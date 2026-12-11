package dev.tokenpulse.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class BrowserLauncher {

    private static final Logger log = LoggerFactory.getLogger(BrowserLauncher.class);

    private final TokenPulseProperties properties;
    private final Environment environment;

    public BrowserLauncher(TokenPulseProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady(ApplicationReadyEvent event) {
        if (!properties.getTokenpulse().shouldOpenBrowser()) {
            return;
        }
        int port = resolvePort(event.getApplicationContext());
        openLocalUrl(port);
    }

    private int resolvePort(ApplicationContext context) {
        if (context instanceof WebServerApplicationContext webContext && webContext.getWebServer() != null) {
            return webContext.getWebServer().getPort();
        }
        return environment.getProperty("server.port", Integer.class, 7788);
    }

    public static void openLocalUrl(int port) {
        String url = "http://127.0.0.1:" + port;
        try {
            new ProcessBuilder("open", url).start();
            log.info("Opened TokenPulse in default browser: {}", url);
        } catch (IOException ex) {
            log.warn("Could not auto-open browser for {}: {}", url, ex.getMessage());
        }
    }
}
