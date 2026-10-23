package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * {@link Driver#parseURL} is the answer to "what does this URL say", which ported code and pgjdbc's
 * own DataSource tests ask before connecting. It reports pgjdbc's property spellings, not the
 * native driver's, and reports null rather than throwing for a URL it does not accept.
 */
class DriverParseUrlTest {

    private static String host(Properties p) {
        return p.getProperty(PGProperty.PG_HOST.getName());
    }

    private static String port(Properties p) {
        return p.getProperty(PGProperty.PG_PORT.getName());
    }

    private static String database(Properties p) {
        return p.getProperty(PGProperty.PG_DBNAME.getName());
    }

    @Test
    void splitsHostPortAndDatabase() {
        Properties p = Driver.parseURL("jdbc:postgresql://db.example.com:5433/orders", null);
        assertEquals("db.example.com", host(p));
        assertEquals("5433", port(p));
        assertEquals("orders", database(p));
    }

    @Test
    void appliesLibpqDefaultsForAnOmittedHostOrPort() {
        Properties p = Driver.parseURL("jdbc:postgresql:///orders", null);
        assertEquals("localhost", host(p));
        assertEquals("5432", port(p));
        assertEquals("orders", database(p));

        // The bare form names only a database, on the local server.
        Properties bare = Driver.parseURL("jdbc:postgresql:orders", null);
        assertEquals("localhost", host(bare));
        assertEquals("5432", port(bare));
        assertEquals("orders", database(bare));
    }

    @Test
    void keepsAnIpv6LiteralWhole() {
        Properties p = Driver.parseURL("jdbc:postgresql://[::1]:5433/orders", null);
        assertEquals("[::1]", host(p));
        assertEquals("5433", port(p));

        Properties noPort = Driver.parseURL("jdbc:postgresql://[::1]/orders", null);
        assertEquals("[::1]", host(noPort));
        assertEquals("5432", port(noPort));
    }

    @Test
    void queryParametersKeepTheirPgjdbcSpelling() {
        Properties p =
                Driver.parseURL("jdbc:postgresql://localhost/test?prepareThreshold=7&ApplicationName=a%20b", null);
        assertEquals("7", p.getProperty(PGProperty.PREPARE_THRESHOLD.getName()));
        assertEquals("a b", p.getProperty("ApplicationName"));
    }

    @Test
    void defaultsAreCarriedThroughAndOverriddenByTheUrl() {
        Properties defaults = new Properties();
        defaults.setProperty("user", "from-defaults");
        defaults.setProperty("ApplicationName", "from-defaults");

        Properties p = Driver.parseURL("jdbc:postgresql://localhost/test?ApplicationName=from-url", defaults);

        assertEquals("from-defaults", p.getProperty("user"));
        assertEquals("from-url", p.getProperty("ApplicationName"));
    }

    @Test
    void reportsNullForAUrlItDoesNotAccept() {
        assertNull(Driver.parseURL("jdbc:mysql://localhost/test", null));
        assertNull(Driver.parseURL(null, null));
        // A port that is not a port makes the whole URL unacceptable, not partly understood.
        assertNull(Driver.parseURL("jdbc:postgresql://localhost:not-a-port/test", null));
        assertNull(Driver.parseURL("jdbc:postgresql://localhost:99999/test", null));
    }

    @Test
    void decodesEscapesWithoutMangling() {
        Properties p = Driver.parseURL("jdbc:postgresql://h/caf\u00e9%20db?ApplicationName=\u00fc%2Bx", null);
        assertEquals("caf\u00e9 db", database(p));
        assertEquals("\u00fc+x", p.getProperty("ApplicationName"));
    }

    @Test
    void reportsNullForAMalformedEscape() {
        assertNull(Driver.parseURL("jdbc:postgresql://h/db?password=a%zz", null));
        assertNull(Driver.parseURL("jdbc:postgresql://h/d%4", null));
    }

    @Test
    void connectRefusesAMalformedEscapeAsSqlException() {
        SQLException e = assertThrows(SQLException.class, () -> new Driver()
                .connect("jdbc:postgresql://127.0.0.1:1/db?password=a%zz", new Properties()));
        assertFalse(e.getMessage().contains("a%zz"), e.getMessage());
    }
}
