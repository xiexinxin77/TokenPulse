package dev.tokenpulse.store;

import dev.tokenpulse.config.DataDirPermissions;
import dev.tokenpulse.config.SingleInstanceLock;
import dev.tokenpulse.config.TokenPulseProperties;
import jakarta.annotation.PreDestroy;
import org.duckdb.DuckDBConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

@Component
public class DuckDbConfig {

    private static final Logger log = LoggerFactory.getLogger(DuckDbConfig.class);

    private final Path dbPath;
    private final DuckDBConnection writeConnection;

    public DuckDbConfig(TokenPulseProperties properties, SingleInstanceLock singleInstanceLock)
            throws IOException, SQLException {
        // singleInstanceLock parameter guarantees the instance lock is acquired before DuckDB opens the DB file.
        Path dataDir = properties.resolveDataDir();
        DataDirPermissions.ensureDir700(dataDir);
        this.dbPath = dataDir.resolve("tokenpulse.duckdb");

        String jdbcUrl = "jdbc:duckdb:" + dbPath.toAbsolutePath();
        Connection conn = DriverManager.getConnection(jdbcUrl, connectionProperties(properties));
        if (!(conn instanceof DuckDBConnection duckConn)) {
            conn.close();
            throw new IllegalStateException("Expected DuckDBConnection for " + jdbcUrl);
        }
        this.writeConnection = duckConn;
        DataDirPermissions.ensureFile600(dbPath);
        log.info("Opened embedded DuckDB at {}", dbPath.toAbsolutePath());
    }

    /**
     * Optional DuckDB limits from {@code tokenpulse.duckdb.*}; blank / 0 keeps DuckDB defaults.
     */
    static Properties connectionProperties(TokenPulseProperties properties) {
        TokenPulseProperties.DuckDbProperties duck = properties.getTokenpulse().getDuckdb();
        Properties props = new Properties();
        if (duck.getMemoryLimit() != null && !duck.getMemoryLimit().isBlank()) {
            props.setProperty("memory_limit", duck.getMemoryLimit().trim());
        }
        if (duck.getThreads() > 0) {
            props.setProperty("threads", Integer.toString(duck.getThreads()));
        }
        return props;
    }

    public Path dbPath() {
        return dbPath;
    }

    /**
     * Returns the single exclusive writer connection. Callers must serialize writes against it.
     */
    public Connection writeConnection() {
        return writeConnection;
    }

    /**
     * Opens a lightweight duplicate connection sharing the same in-process DuckDB instance.
     * Caller must close the returned connection when done.
     */
    public Connection openReadConnection() throws SQLException {
        return writeConnection.duplicate();
    }

    @PreDestroy
    public void close() {
        try {
            if (!writeConnection.isClosed()) {
                writeConnection.close();
            }
            DataDirPermissions.ensureFile600(dbPath);
        } catch (SQLException | IOException ex) {
            log.warn("Error closing DuckDB connection: {}", ex.getMessage());
        }
    }
}
