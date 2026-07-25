package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.ClientInfoStatus;
import java.sql.Connection;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * The JDBC honesty fixes (N1.21) against a real server: setClientInfo fails loudly for
 * properties the driver does not support, and statement warnings are scoped per statement
 * instead of exposing the connection-wide chain.
 */
class ClientInfoAndWarningsIT extends AbstractJdbcPostgresIT {

    @Test
    void setClientInfoRejectsUnsupportedProperty() throws SQLException {
        try (Connection conn = connect()) {
            SQLClientInfoException e =
                    assertThrows(SQLClientInfoException.class, () -> conn.setClientInfo("ClientUser", "someone"));
            assertEquals(
                    ClientInfoStatus.REASON_UNKNOWN_PROPERTY,
                    e.getFailedProperties().get("ClientUser"));
            // The supported property still round-trips (application_name via ParameterStatus).
            conn.setClientInfo("ApplicationName", "pg-java-it");
            assertEquals("pg-java-it", conn.getClientInfo("ApplicationName"));
        }
    }

    @Test
    void setClientInfoPropertiesReportsEveryUnsupportedKey() throws SQLException {
        try (Connection conn = connect()) {
            Properties props = new Properties();
            props.setProperty("ApplicationName", "batch-app");
            props.setProperty("ClientHostname", "example.invalid");
            SQLClientInfoException e = assertThrows(SQLClientInfoException.class, () -> conn.setClientInfo(props));
            assertEquals(
                    ClientInfoStatus.REASON_UNKNOWN_PROPERTY,
                    e.getFailedProperties().get("ClientHostname"));
            assertEquals("batch-app", conn.getClientInfo("ApplicationName"), "the supported key was still applied");
        }
    }

    @Test
    void statementWarningsAreScopedToTheStatement() throws SQLException {
        try (Connection conn = connect();
                Statement first = conn.createStatement();
                Statement second = conn.createStatement()) {
            first.execute("DO $$ BEGIN RAISE NOTICE 'first notice'; END $$");
            SQLWarning firstWarning = first.getWarnings();
            assertNotNull(firstWarning, "the executing statement must see its own notice");
            assertTrue(firstWarning.getMessage().contains("first notice"), firstWarning.getMessage());

            second.execute("DO $$ BEGIN RAISE NOTICE 'second notice'; END $$");
            SQLWarning secondWarning = second.getWarnings();
            assertNotNull(secondWarning);
            assertTrue(secondWarning.getMessage().contains("second notice"), secondWarning.getMessage());
            // Scoped: the earlier statement's notice must not appear in this statement's chain.
            assertFalse(
                    secondWarning.getMessage().contains("first notice"),
                    "statement warnings must not include earlier statements' notices");

            // Re-execution clears the statement's chain automatically (JDBC).
            second.execute("SELECT 1");
            assertNull(second.getWarnings(), "a fresh execution starts a fresh warning chain");

            // A statement-local clear must not clear the connection-level chain.
            first.clearWarnings();
            assertNull(first.getWarnings());
            assertNotNull(conn.getWarnings(), "the connection-wide chain survives a statement clear");
        }
    }
}
