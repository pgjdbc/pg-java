package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.ConnectionStringParser;
import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.SslMode;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Drives the {@link ConnectionStringParser} end to end against a real PostgreSQL: a connection
 * string built from the shared container's coordinates is parsed into a config and then used to
 * open a live connection, exercising both the {@code postgresql://} URI form and the libpq
 * key-value form (ADR-0004, compatibility / connection strings; ADR-0003).
 */
@Timeout(60)
class ConnectionStringIT extends AbstractPostgresIT {

    /** Builds the {@code postgresql://} base URL pointing at the shared test container. */
    private static String baseUrl() {
        String host = POSTGRES.getHost();
        int port = POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT);
        return "postgresql://"
                + POSTGRES.getUsername()
                + ":"
                + POSTGRES.getPassword()
                + "@"
                + host
                + ":"
                + port
                + "/"
                + POSTGRES.getDatabaseName();
    }

    /** Decodes the single value produced by {@code sql} as {@code type}. */
    private static <T> T selectAs(CoreConnection connection, String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    @Test
    void connectsViaUriString() {
        try (CoreConnection connection =
                PgConnections.connect(ConnectionStringParser.parse(baseUrl() + "?sslmode=disable"))) {
            assertEquals(1, selectAs(connection, "SELECT 1", Integer.class));
        }
    }

    @Test
    void applicationNameFromUrl() {
        try (CoreConnection connection = PgConnections.connect(
                ConnectionStringParser.parse(baseUrl() + "?sslmode=disable&application_name=connstr-it"))) {
            assertEquals(
                    "connstr-it", selectAs(connection, "SELECT current_setting('application_name')", String.class));
        }
    }

    @Test
    void sslModeParsedFromUrl() {
        assertEquals(
                SslMode.DISABLE,
                ConnectionStringParser.parse(baseUrl() + "?sslmode=disable").sslMode());
    }

    @Test
    void keyValueForm() {
        String host = POSTGRES.getHost();
        int port = POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT);
        String keyValue = "host=" + host
                + " port=" + port
                + " user=" + POSTGRES.getUsername()
                + " password=" + POSTGRES.getPassword()
                + " dbname=" + POSTGRES.getDatabaseName()
                + " sslmode=disable";
        try (CoreConnection connection = PgConnections.connect(ConnectionStringParser.parse(keyValue))) {
            assertEquals(1, selectAs(connection, "SELECT 1", Integer.class));
        }
    }

    @Test
    void databaseAndUserParsed() {
        var config = ConnectionStringParser.parse(baseUrl() + "?sslmode=disable");
        assertEquals(POSTGRES.getDatabaseName(), config.database());
        assertEquals(POSTGRES.getUsername(), config.user());
    }

    @Test
    void connectTimeoutParam() {
        var config = ConnectionStringParser.parse(baseUrl() + "?sslmode=disable&connect_timeout=15");
        assertEquals(Duration.ofSeconds(15), config.connectTimeout());
        try (CoreConnection connection = PgConnections.connect(config)) {
            assertEquals(1, selectAs(connection, "SELECT 1", Integer.class));
        }
    }
}
