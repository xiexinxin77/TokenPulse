package dev.tokenpulse.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class SchemaMigrator {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigrator.class);
    private static final Pattern MIGRATION_NAME = Pattern.compile("^V(\\d+)__(.+)\\.sql$");

    private final DuckDbConfig duckDb;
    private int currentVersion;

    public SchemaMigrator(DuckDbConfig duckDb) throws IOException, SQLException {
        this.duckDb = duckDb;
        migrate();
    }

    public int currentVersion() {
        return currentVersion;
    }

    public final void migrate() throws IOException, SQLException {
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            ensureSchemaVersionTable(conn);
            Set<Integer> applied = loadAppliedVersions(conn);
            List<MigrationScript> scripts = discoverMigrations();

            for (MigrationScript script : scripts) {
                if (applied.contains(script.version())) {
                    continue;
                }
                applyMigration(conn, script);
                applied.add(script.version());
            }

            this.currentVersion = applied.stream().mapToInt(Integer::intValue).max().orElse(0);
        }
    }

    private void ensureSchemaVersionTable(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS schema_version (
                        version INTEGER PRIMARY KEY,
                        applied_at TIMESTAMP NOT NULL
                    )
                    """);
        }
    }

    private Set<Integer> loadAppliedVersions(Connection conn) throws SQLException {
        Set<Integer> versions = new HashSet<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT version FROM schema_version")) {
            while (rs.next()) {
                versions.add(rs.getInt(1));
            }
        }
        return versions;
    }

    private List<MigrationScript> discoverMigrations() throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath*:db/migration/V*__*.sql");
        List<MigrationScript> scripts = new ArrayList<>();
        for (Resource resource : resources) {
            String filename = resource.getFilename();
            if (filename == null) {
                continue;
            }
            Matcher matcher = MIGRATION_NAME.matcher(filename);
            if (!matcher.matches()) {
                continue;
            }
            int version = Integer.parseInt(matcher.group(1));
            String sql = resource.getContentAsString(StandardCharsets.UTF_8);
            scripts.add(new MigrationScript(version, filename, sql));
        }
        scripts.sort(Comparator.comparingInt(MigrationScript::version));
        return scripts;
    }

    private void applyMigration(Connection conn, MigrationScript script) throws SQLException {
        boolean prevAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            for (String statementSql : splitStatements(script.sql())) {
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute(statementSql);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO schema_version (version, applied_at) VALUES (?, current_timestamp)")) {
                ps.setInt(1, script.version());
                ps.executeUpdate();
            }
            conn.commit();
            log.info("Applied DuckDB migration V{} ({})", script.version(), script.filename());
        } catch (SQLException ex) {
            try {
                conn.rollback();
            } catch (SQLException suppressed) {
                ex.addSuppressed(suppressed);
            }
            throw ex;
        } finally {
            conn.setAutoCommit(prevAutoCommit);
        }
    }

    static List<String> splitStatements(String sql) {
        StringBuilder cleaned = new StringBuilder(sql.length());
        for (String line : sql.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("--")) {
                continue;
            }
            cleaned.append(line).append('\n');
        }
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (c == '\'') {
                inSingleQuote = !inSingleQuote;
                current.append(c);
            } else if (c == ';' && !inSingleQuote) {
                String stmt = current.toString().trim();
                if (!stmt.isEmpty()) {
                    statements.add(stmt);
                }
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        String tail = current.toString().trim();
        if (!tail.isEmpty()) {
            statements.add(tail);
        }
        return statements;
    }

    private record MigrationScript(int version, String filename, String sql) {
    }
}
