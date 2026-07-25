package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.postgresql.Driver;

/**
 * Pins pgjdbc's {@code logServerErrorDetail} contract through the compat surface (mirrors pgjdbc's
 * LogServerMessagePropertyTest): by default (and with {@code =true}) the exception message carries
 * the server Detail -- including on the batch path -- while {@code =false} strips Detail/Hint (which
 * can embed data values) from the message, batch and non-batch alike.
 */
class LogServerMessageCompatIT extends AbstractCompatPostgresIT {

    private static final String SECRET = "some_secret_value";
    private static final String PK = "lsm_test_pk";

    /** Runs a duplicate-key violation (plain or batch) and returns the exception message. */
    private String violate(String props, boolean batch) throws SQLException {
        Properties info = new Properties();
        info.setProperty("user", pgUser());
        info.setProperty("password", pgPassword());
        info.setProperty("sslmode", "disable");
        if (props != null) {
            String[] kv = props.split("=");
            info.setProperty(kv[0], kv[1]);
        }
        String url = "jdbc:postgresql://" + pgHost() + ":" + pgPort() + "/" + pgDatabase();
        try (Connection con = new Driver().connect(url, info)) {
            try (Statement st = con.createStatement()) {
                st.execute("CREATE TEMP TABLE lsm_test (id text, CONSTRAINT " + PK + " PRIMARY KEY (id))");
            }
            String insert = "INSERT INTO lsm_test (id) VALUES ('" + SECRET + "')";
            try {
                if (batch) {
                    try (PreparedStatement ps = con.prepareStatement(insert)) {
                        ps.addBatch();
                        ps.addBatch();
                        ps.executeBatch();
                    }
                } else {
                    try (Statement st = con.createStatement()) {
                        st.execute(insert);
                        st.execute(insert);
                    }
                }
            } catch (SQLException e) {
                assertEquals("23505", e.getSQLState(), "must be a unique violation");
                return e.getMessage();
            }
            fail("a duplicate key exception should have occurred");
            return null;
        }
    }

    private static void assertContains(String message, String text) {
        assertTrue(
                message.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)),
                "message must contain '" + text + "': " + message);
    }

    private static void assertNotContains(String message, String text) {
        assertFalse(
                message.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)),
                "message must not contain '" + text + "': " + message);
    }

    @Test
    void defaultsIncludeDetail() throws SQLException {
        String message = violate(null, false);
        assertContains(message, PK);
        assertContains(message, SECRET);
    }

    @Test
    void explicitlyEnabledIncludesDetail() throws SQLException {
        String message = violate("logServerErrorDetail=true", false);
        assertContains(message, PK);
        assertContains(message, SECRET);
    }

    @Test
    void disabledStripsDetail() throws SQLException {
        String message = violate("logServerErrorDetail=false", false);
        assertContains(message, PK);
        assertNotContains(message, "Detail:");
        assertNotContains(message, SECRET);
    }

    @Test
    void batchDefaultsIncludeDetail() throws SQLException {
        String message = violate(null, true);
        assertContains(message, PK);
        assertContains(message, SECRET);
    }

    @Test
    void batchDisabledStripsDetail() throws SQLException {
        String message = violate("logServerErrorDetail=false", true);
        assertContains(message, PK);
        assertNotContains(message, "Detail:");
        assertNotContains(message, SECRET);
    }
}
