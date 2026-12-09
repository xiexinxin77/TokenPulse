package dev.tokenpulse.web;

import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.store.DuckDbConfig;
import dev.tokenpulse.store.SchemaMigrator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private final DuckDbConfig duckDb;
    private final SchemaMigrator schemaMigrator;
    private final TokenPulseProperties properties;

    public HealthController(
            DuckDbConfig duckDb,
            SchemaMigrator schemaMigrator,
            TokenPulseProperties properties) {
        this.duckDb = duckDb;
        this.schemaMigrator = schemaMigrator;
        this.properties = properties;
    }

    @GetMapping("/health")
    public Map<String, Object> health() throws SQLException {
        List<String> tables = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT table_name FROM information_schema.tables "
                             + "WHERE table_schema = 'main' ORDER BY table_name")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "ok");
        result.put("platform", "macOS");
        result.put("timezone", properties.getTimezone());
        result.put("serverTime", OffsetDateTime.now(properties.zoneId()).toString());
        result.put("schemaVersion", schemaMigrator.currentVersion());
        result.put("tables", tables);
        return result;
    }
}
