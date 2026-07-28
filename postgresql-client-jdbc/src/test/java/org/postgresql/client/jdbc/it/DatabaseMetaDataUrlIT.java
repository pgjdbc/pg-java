package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * {@code DatabaseMetaData.getURL()} has to describe the connection it belongs to, because callers
 * reconnect from it -- connection pools do, and so does pgjdbc's own test utility when it opens a
 * privileged session to terminate a backend.
 *
 * <p>This runs against Testcontainers, which publishes the server on an ephemeral port, so a URL
 * that quietly assumed the default 5432 fails here. That is the bug this test exists for: it did,
 * and only showed up on a non-default port.
 */
class DatabaseMetaDataUrlIT extends AbstractJdbcPostgresIT {

    @Test
    void urlCarriesTheHostAndPortTheConnectionActuallyUses() throws SQLException {
        try (Connection con = connect()) {
            String url = con.getMetaData().getURL();
            assertTrue(url.startsWith("jdbc:postgresql://"), () -> "not a postgresql URL: " + url);
            assertTrue(url.contains(pgHost()), () -> "URL omits the host: " + url);
            assertTrue(url.contains(":" + pgPort()), () -> "URL omits the port: " + url);
            assertTrue(url.endsWith("/" + pgDatabase()), () -> "URL omits the database: " + url);
        }
    }

    /** The point of the URL: another connection can be opened from it. */
    @Test
    void reconnectingFromTheReportedUrlReachesTheSameServer() throws SQLException {
        try (Connection con = connect()) {
            String url = con.getMetaData().getURL();
            Properties props = new Properties();
            props.setProperty("user", pgUser());
            props.setProperty("password", pgPassword());
            props.setProperty("sslmode", "disable");
            props.setProperty("allowUnencryptedPasswordAuth", "true");

            try (Connection reconnected = DriverManager.getConnection(url, props);
                    Statement stmt = reconnected.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT current_database()")) {
                assertTrue(rs.next());
                assertEquals(pgDatabase(), rs.getString(1));
            }
        }
    }
}
