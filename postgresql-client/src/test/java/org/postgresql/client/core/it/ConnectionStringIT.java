package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.SslMode;
import org.postgresql.client.core.internal.jdbc.ConnectionStringParser;

/**
 * Drives the {@link ConnectionStringParser} end to end against a real PostgreSQL: a connection
 * string built from the shared server's coordinates is parsed into a config and then used to
 * open a live connection, exercising both the {@code postgresql://} URI form and the libpq
 * key-value form (ADR-0004, compatibility / connection strings; ADR-0003).
 */
@Timeout(60)
class ConnectionStringIT extends AbstractPostgresIT {

    /** Builds the {@code postgresql://} base URL pointing at the server under test. */
    private static String baseUrl() {
        return "postgresql://" + pgUser() + ":" + pgPassword() + "@" + pgHost() + ":" + pgPort() + "/" + pgDatabase();
    }

    /** Decodes the single value produced by {@code sql} as {@code type}. */
    private static <T> T selectAs(PgConnection connection, String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    @Test
    void connectsViaUriString() {
        try (PgConnection connection = PgConnections.connect(
                ConnectionStringParser.parse(baseUrl() + "?sslmode=disable&allowUnencryptedPasswordAuth=true"))) {
            assertEquals(1, selectAs(connection, "SELECT 1", Integer.class));
        }
    }

    @Test
    void applicationNameFromUrl() {
        try (PgConnection connection = PgConnections.connect(ConnectionStringParser.parse(
                baseUrl() + "?sslmode=disable&allowUnencryptedPasswordAuth=true&application_name=connstr-it"))) {
            assertEquals(
                    "connstr-it", selectAs(connection, "SELECT current_setting('application_name')", String.class));
        }
    }

    @Test
    void sslModeParsedFromUrl() {
        assertEquals(
                SslMode.DISABLE,
                ConnectionStringParser.parse(baseUrl() + "?sslmode=disable&allowUnencryptedPasswordAuth=true")
                        .sslMode());
    }

    @Test
    void keyValueForm() {
        String keyValue = "host=" + pgHost()
                + " port=" + pgPort()
                + " user=" + pgUser()
                + " password=" + pgPassword()
                + " dbname=" + pgDatabase()
                + " sslmode=disable allowUnencryptedPasswordAuth=true";
        try (PgConnection connection = PgConnections.connect(ConnectionStringParser.parse(keyValue))) {
            assertEquals(1, selectAs(connection, "SELECT 1", Integer.class));
        }
    }

    @Test
    void databaseAndUserParsed() {
        var config = ConnectionStringParser.parse(baseUrl() + "?sslmode=disable&allowUnencryptedPasswordAuth=true");
        assertEquals(pgDatabase(), config.database());
        assertEquals(pgUser(), config.user());
    }

    @Test
    void connectTimeoutParam() {
        var config = ConnectionStringParser.parse(
                baseUrl() + "?sslmode=disable&allowUnencryptedPasswordAuth=true&connect_timeout=15");
        assertEquals(Duration.ofSeconds(15), config.connectTimeout());
        try (PgConnection connection = PgConnections.connect(config)) {
            assertEquals(1, selectAs(connection, "SELECT 1", Integer.class));
        }
    }
}
