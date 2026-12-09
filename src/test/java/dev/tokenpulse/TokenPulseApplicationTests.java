package dev.tokenpulse;

import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.store.DuckDbConfig;
import dev.tokenpulse.store.SchemaMigrator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "tokenpulse.single-instance-lock=true",
        "ingest.enabled=false"
})
@AutoConfigureMockMvc
class TokenPulseApplicationTests {

    @TempDir
    static Path tempDataDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("tokenpulse.data-dir", () -> tempDataDir.toAbsolutePath().toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TokenPulseProperties properties;

    @Autowired
    private DuckDbConfig duckDb;

    @Autowired
    private SchemaMigrator schemaMigrator;

    @Test
    void fixedBeijingTimezoneAndDefaultMacSources() {
        assertThat(TimeZone.getDefault().toZoneId()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(properties.zoneId()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(properties.getSources()).containsKeys("claude-code", "codex", "antigravity", "claude-desktop");
        assertThat(properties.getSources().get("claude-code").isEnabled()).isTrue();
        assertThat(properties.getSources().get("claude-desktop").isEnabled()).isFalse();
    }

    @Test
    void duckDbSchemaMigrationIsIdempotentAndEnforcesPermissions() throws Exception {
        assertThat(schemaMigrator.currentVersion()).isEqualTo(1);
        // Re-running migration must remain idempotent
        schemaMigrator.migrate();
        assertThat(schemaMigrator.currentVersion()).isEqualTo(1);

        Set<String> tables = new HashSet<>();
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT table_name FROM information_schema.tables WHERE table_schema = 'main'")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        assertThat(tables).containsExactlyInAnyOrder(
                "usage_event",
                "agg_hourly",
                "session_summary",
                "source_file",
                "parse_error",
                "anomaly",
                "schema_version"
        );

        String dirPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(tempDataDir));
        String dbPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(duckDb.dbPath()));
        assertThat(dirPerms).isEqualTo("rwx------");
        assertThat(dbPerms).isEqualTo("rw-------");
    }

    @Test
    void localRequestsAndSpaForwardSucceed() throws Exception {
        mockMvc.perform(get("/api/v1/health").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"))
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.platform").value("macOS"))
                .andExpect(jsonPath("$.timezone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.schemaVersion").value(1));

        mockMvc.perform(get("/overview").header("Host", "localhost"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
    }

    @Test
    void rejectsNonLocalHostCrossOriginAndMissingCsrfHeader() throws Exception {
        mockMvc.perform(get("/api/v1/health").header("Host", "evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN_HOST"));

        mockMvc.perform(get("/api/v1/health").header("Host", "192.168.1.5"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN_HOST"));

        mockMvc.perform(get("/api/v1/health")
                        .header("Host", "127.0.0.1")
                        .header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN_ORIGIN"));

        mockMvc.perform(post("/api/v1/sources/claude-code/rescan")
                        .header("Host", "127.0.0.1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("MISSING_CSRF_HEADER"));
    }
}
