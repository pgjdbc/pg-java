package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Map;
import javax.sql.ConnectionPoolDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.internal.jdbc.ConnectionStringParser;

/**
 * Unit tests for {@link PgSimpleDataSource} (N1.18): the JavaBeans property surface and its mapping
 * onto the driver URL/properties. Bean-level only -- no connection is ever attempted (the one
 * {@code getConnection} test uses a non-PostgreSQL URL, which the driver rejects before any I/O).
 */
class PgSimpleDataSourceTest {

    @Test
    void defaultsMatchPostgresConventions() throws SQLException {
        PgSimpleDataSource ds = new PgSimpleDataSource();

        assertEquals("localhost", ds.getServerName());
        assertEquals(5432, ds.getPortNumber());
        assertNull(ds.getDatabaseName());
        assertNull(ds.getUser());
        assertNull(ds.getUrl());
        assertNull(ds.getApplicationName());
        assertEquals(0, ds.getLoginTimeout());
        assertNull(ds.getLogWriter());
    }

    @Test
    void discretePropertySettersRoundTrip() {
        PgSimpleDataSource ds = new PgSimpleDataSource();

        ds.setServerName("db.example.com");
        ds.setPortNumber(5433);
        ds.setDatabaseName("appdb");
        ds.setUser("appuser");
        ds.setPassword("secret"); // write-only by design: no getPassword to leak it
        ds.setApplicationName("dsring-test");

        assertEquals("db.example.com", ds.getServerName());
        assertEquals(5433, ds.getPortNumber());
        assertEquals("appdb", ds.getDatabaseName());
        assertEquals("appuser", ds.getUser());
        assertEquals("dsring-test", ds.getApplicationName());
    }

    @Test
    void urlPropertyRoundTrips() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        String url = "jdbc:postgresql://db.example.com:5433/appdb";

        ds.setUrl(url);

        assertEquals(url, ds.getUrl());

        ds.setUrl(null);
        assertNull(ds.getUrl());
    }

    @Test
    void explicitUrlTakesPrecedenceOverDiscreteFields() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        ds.setServerName("ignored.example.com");
        ds.setPortNumber(9999);
        ds.setDatabaseName("ignored");
        // A URL the driver does not claim: connect() returns null (JDBC contract) with no I/O,
        // and the data source reports the URL it actually used -- proving the URL won.
        ds.setUrl("jdbc:mysql://example.invalid/otherdb");

        SQLException ex = assertThrows(SQLException.class, ds::getConnection);
        assertTrue(
                ex.getMessage().contains("jdbc:mysql://example.invalid/otherdb"),
                "the failure should name the explicit URL, not one built from the discrete fields");
    }

    /** The config the core parser builds from the data source's URL; the user travels separately. */
    private static PgConnectionConfig parseEffectiveUrl(PgSimpleDataSource ds) {
        String url = ds.effectiveUrl().substring("jdbc:".length());
        return ConnectionStringParser.parse(url + (url.contains("?") ? "&" : "?") + "user=app", Map.of());
    }

    @Test
    void databaseNameCannotInjectUrlParameters() {
        // The bean fields are spliced into a URL whose query values outrank the bean's own
        // properties; an unencoded database name could turn off sslmode or replace the user.
        PgSimpleDataSource ds = new PgSimpleDataSource();
        ds.setServerName("db.example.com");
        ds.setDatabaseName("app?sslmode=disable&user=mallory&application_name=");

        PgConnectionConfig config = parseEffectiveUrl(ds);
        assertEquals("app?sslmode=disable&user=mallory&application_name=", config.database());
        assertEquals("db.example.com", config.hosts().get(0).host());
        assertFalse(ds.effectiveUrl().contains("?"), ds.effectiveUrl());
    }

    @Test
    void databaseNameWithNonAsciiRoundTrips() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        ds.setDatabaseName("caf\u00e9 db");
        assertEquals("caf\u00e9 db", parseEffectiveUrl(ds).database());
    }

    @Test
    void serverNameThatWouldEndTheHostIsRefused() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        for (String bad : new String[] {
            "evil?sslmode=disable&x=", "evil/db", "user@evil", "a,b", "evil#x", "evil x", "evil%2f", "evil&x=1"
        }) {
            assertThrows(IllegalArgumentException.class, () -> ds.setServerName(bad), bad);
        }
        assertEquals("localhost", ds.getServerName());
        ds.setServerName("[::1]");
        ds.setServerName("db-1.example.com");
        assertEquals("db-1.example.com", ds.getServerName());
    }

    @Test
    void rejectedUrlIsRedactedInTheMessage() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        for (String url : new String[] {
            "postgresql://app:s3cret@db.example.com/app",
            "jdbc:postgresq://app:s3cret@db.example.com/app",
            "postgresql://db.example.com/app?password=s3cret",
            "jdbc:mysql://db.example.com/app?user=app&password=s3cret"
        }) {
            ds.setUrl(url);
            SQLException e = assertThrows(SQLException.class, ds::getConnection, url);
            assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
            assertTrue(e.getMessage().contains("db.example.com"), e.getMessage());
        }
    }

    @Test
    void loginTimeoutRoundTripsAndRejectsNegative() throws SQLException {
        PgSimpleDataSource ds = new PgSimpleDataSource();

        ds.setLoginTimeout(17);
        assertEquals(17, ds.getLoginTimeout());

        ds.setLoginTimeout(0);
        assertEquals(0, ds.getLoginTimeout());

        assertThrows(SQLException.class, () -> ds.setLoginTimeout(-1));
        assertEquals(0, ds.getLoginTimeout(), "a rejected value must not change the setting");
    }

    @Test
    void logWriterRoundTrips() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        PrintWriter writer = new PrintWriter(new StringWriter());

        ds.setLogWriter(writer);
        assertSame(writer, ds.getLogWriter());

        ds.setLogWriter(null);
        assertNull(ds.getLogWriter());
    }

    @Test
    void unwrapAndIsWrapperForCoverOwnInterfaces() throws SQLException {
        PgSimpleDataSource ds = new PgSimpleDataSource();

        assertTrue(ds.isWrapperFor(DataSource.class));
        assertTrue(ds.isWrapperFor(PgSimpleDataSource.class));
        assertSame(ds, ds.unwrap(DataSource.class));
        assertSame(ds, ds.unwrap(PgSimpleDataSource.class));

        assertFalse(ds.isWrapperFor(ConnectionPoolDataSource.class));
        assertThrows(SQLException.class, () -> ds.unwrap(ConnectionPoolDataSource.class));
    }

    @Test
    void parentLoggerIsUnsupported() {
        PgSimpleDataSource ds = new PgSimpleDataSource();

        assertThrows(SQLFeatureNotSupportedException.class, ds::getParentLogger);
    }
}
