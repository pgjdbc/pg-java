package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises the live server-parameter (ParameterStatus) map against a real PostgreSQL (ADR-0003).
 *
 * <p>Per the wire protocol's asynchronous-message model, the server emits a {@code ParameterStatus}
 * report whenever a GUC marked {@code GUC_REPORT} changes value (and once for each such GUC during
 * startup). The driver routes these reports through
 * {@link CoreConnection#applyParameterStatus(String, String)} (see {@code pullNonAsync}), which
 * updates the map returned by {@link CoreConnection#parameters()}. The reported GUCs are a fixed
 * set: application_name, client_encoding, DateStyle, IntervalStyle, TimeZone, server_version,
 * server_encoding, integer_datetimes, standard_conforming_strings, is_superuser,
 * session_authorization, and in_hot_standby; notably {@code search_path} and {@code
 * statement_timeout} are NOT reported.
 *
 * <p>Unlike {@link RuntimeParametersIT} (which covers connect-time parameters and authoritative
 * {@code current_setting()} reads), this class focuses on the live {@code parameters()} map being
 * refreshed after a {@code SET} changes a reported GUC at runtime. Each test uses a fresh
 * connection because {@code SET} mutates session state.
 */
@Timeout(60)
class ServerParameterStatusIT extends AbstractPostgresIT {

    /** Runs a statement via the simple protocol and drains/closes it (releasing the connection). */
    private static void run(CoreConnection c, String sql) {
        c.execute(sql).close();
    }

    /** Reads a GUC back from the server via current_setting (the authoritative value). */
    private static String setting(CoreConnection c, String name) {
        try (PgResultStream rs = c.execute("SELECT current_setting('" + name + "')")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void timeZoneUpdatePropagates() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            run(c, "SET TimeZone TO 'UTC'");
            assertEquals("UTC", c.parameters().get("TimeZone"));
            run(c, "SET TimeZone TO 'America/New_York'");
            assertEquals("America/New_York", c.parameters().get("TimeZone"));
        }
    }

    @Test
    void applicationNameUpdatePropagates() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            run(c, "SET application_name TO 'psit'");
            assertEquals("psit", c.parameters().get("application_name"));
        }
    }

    @Test
    void dateStyleUpdatePropagates() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            run(c, "SET DateStyle TO 'German, DMY'");
            String reported = c.parameters().get("DateStyle");
            assertNotNull(reported, "DateStyle should be reported via ParameterStatus");
            assertTrue(reported.contains("German"), "reported DateStyle should contain German: " + reported);
        }
    }

    @Test
    void initialParametersPresent() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // These GUC_REPORT variables are sent during startup, before the first query runs.
            assertNotNull(c.parameters().get("server_version"), "server_version should be present at startup");
            assertEquals("UTF8", c.parameters().get("client_encoding"));
            assertNotNull(c.parameters().get("DateStyle"), "DateStyle should be present at startup");
            assertNotNull(c.parameters().get("TimeZone"), "TimeZone should be present at startup");
        }
    }

    @Test
    void nonReportedGucDoesNotAppear() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            run(c, "SET statement_timeout TO '1234ms'");
            // The server applied it (authoritative read via current_setting)...
            assertEquals("1234ms", setting(c, "statement_timeout"));
            // ...but statement_timeout is not a GUC_REPORT variable, so no ParameterStatus arrives
            // and the live map never tracks it.
            assertNull(c.parameters().get("statement_timeout"));
            // Restore the default so the session is left clean.
            run(c, "SET statement_timeout TO 0");
        }
    }

    @Test
    void parametersReflectAfterMultipleSets() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            run(c, "SET TimeZone TO 'UTC'");
            run(c, "SET application_name TO 'first'");
            run(c, "SET DateStyle TO 'ISO, MDY'");
            run(c, "SET TimeZone TO 'America/New_York'");
            run(c, "SET application_name TO 'second'");

            assertEquals("America/New_York", c.parameters().get("TimeZone"));
            assertEquals("second", c.parameters().get("application_name"));
            assertTrue(
                    c.parameters().get("DateStyle").startsWith("ISO"),
                    "reported DateStyle should reflect the latest value: "
                            + c.parameters().get("DateStyle"));
        }
    }

    @Test
    void resetRestoresReportedParameter() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // Capture the startup default; the server reports it again on RESET.
            String initialTimeZone = c.parameters().get("TimeZone");
            assertNotNull(initialTimeZone, "TimeZone should be reported at startup");

            run(c, "SET TimeZone TO 'UTC'");
            assertEquals("UTC", c.parameters().get("TimeZone"));

            run(c, "RESET TimeZone");
            String afterReset = c.parameters().get("TimeZone");
            assertNotNull(afterReset, "RESET should also emit a ParameterStatus, keeping TimeZone non-null");
            assertEquals(initialTimeZone, afterReset, "RESET should restore the initial reported TimeZone");
        }
    }
}
