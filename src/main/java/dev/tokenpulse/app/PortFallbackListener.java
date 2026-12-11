package dev.tokenpulse.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Map;

/**
 * In app mode, switches {@code server.port} to 0 (a random free port) when the configured port is taken, so
 * another program on 7788 cannot stop the app from starting. The real port is reported in app.json.
 */
public class PortFallbackListener implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    static final String SOURCE_NAME = "tokenpulsePortFallback";

    private static final Logger log = LoggerFactory.getLogger(PortFallbackListener.class);

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        apply(event.getEnvironment());
    }

    static void apply(ConfigurableEnvironment env) {
        boolean appMode = env.getProperty("tokenpulse.app.enabled", Boolean.class, false);
        boolean fallback = env.getProperty("tokenpulse.app.port-fallback", Boolean.class, true);
        if (!appMode || !fallback) {
            return;
        }
        int port = env.getProperty("server.port", Integer.class, 8080);
        if (port <= 0 || isPortFree(port)) {
            return;
        }
        log.warn("Port {} is in use; app mode will use a random free port.", port);
        env.getPropertySources().addFirst(new MapPropertySource(SOURCE_NAME, Map.of("server.port", 0)));
    }

    static boolean isPortFree(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return true;
        } catch (IOException ex) {
            return false;
        }
    }
}
