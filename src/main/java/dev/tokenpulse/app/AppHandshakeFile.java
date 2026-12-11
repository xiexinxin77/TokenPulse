package dev.tokenpulse.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.config.DataDirPermissions;
import dev.tokenpulse.config.TokenPulseProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes {@code ~/.tokenpulse/app.json} once the backend is ready to serve requests, so the native shell
 * learns the actual port and the access token. The file is created with 600 permissions and removed on
 * shutdown.
 */
@Component
public class AppHandshakeFile {

    public static final String FILE_NAME = "app.json";

    private static final Logger log = LoggerFactory.getLogger(AppHandshakeFile.class);

    private final TokenPulseProperties properties;
    private final AppSession session;
    private final ObjectMapper objectMapper;
    private volatile Path written;

    public AppHandshakeFile(TokenPulseProperties properties, AppSession session, ObjectMapper objectMapper) {
        this.properties = properties;
        this.session = session;
        this.objectMapper = objectMapper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady(ApplicationReadyEvent event) throws IOException {
        if (!session.isEnabled()) {
            return;
        }
        int port = -1;
        if (event.getApplicationContext() instanceof WebServerApplicationContext web && web.getWebServer() != null) {
            port = web.getWebServer().getPort();
        }
        written = write(properties.resolveDataDir(), port, session.token(), ProcessHandle.current().pid());
        log.info("App mode ready on 127.0.0.1:{}; handshake written to {}", port, written);
    }

    Path write(Path dataDir, int port, String token, long pid) throws IOException {
        DataDirPermissions.ensureDir700(dataDir);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pid", pid);
        body.put("port", port);
        body.put("token", token);
        body.put("startedAt", OffsetDateTime.now(properties.zoneId()).toString());
        Path target = dataDir.resolve(FILE_NAME);
        Path tmp = dataDir.resolve(FILE_NAME + ".tmp");
        Files.writeString(tmp, objectMapper.writeValueAsString(body));
        DataDirPermissions.ensureFile600(tmp);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return target;
    }

    @PreDestroy
    public void remove() {
        Path path = written;
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Could not remove {}: {}", path, ex.getMessage());
        }
    }
}
