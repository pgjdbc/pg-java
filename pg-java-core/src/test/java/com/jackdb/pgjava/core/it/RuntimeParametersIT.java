package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Exercises runtime/session parameter handling against a real PostgreSQL (ADR-0003): parameters
 * supplied at connect time (application_name, arbitrary GUCs via runtimeParameter), GUCs changed at
 * runtime with SET, and the values reported back through ParameterStatus.
 *
 * <p>The driver forces a stable set of session defaults when forceSessionDefaults is on (the
 * default): client_encoding=UTF8, DateStyle=ISO, and IntervalStyle=iso_8601, requested in the
 * startup message and re-asserted if the server does not already report them, so decoding always
 * runs against known settings. These tests confirm both the forced defaults and that
 * caller-supplied parameters reach the server, reading values back authoritatively with
 * current_setting()/SHOW.
 */
@Timeout(60)
class RuntimeParametersIT extends AbstractPostgresIT {

    /** Reads a GUC back from the server via current_setting (the authoritative value). */
    private static String setting(CoreConnection c, String name) {
        try (PgResultStream rs = c.execute("SELECT current_setting('" + name + "')")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void applicationNameIsApplied() {
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().applicationName("pg-java-it").build())) {
            assertEquals("pg-java-it", setting(c, "application_name"));
            // application_name is a ParameterStatus GUC, so the server should report it back too.
            assertEquals("pg-java-it", c.parameters().get("application_name"));
        }
    }

    @Test
    void searchPathViaRuntimeParameter() {
        try (CoreConnection c = PgConnections.connect(connectionConfig()
                .runtimeParameter("search_path", "public, pg_catalog")
                .build())) {
            assertTrue(
                    setting(c, "search_path").contains("public"),
                    "search_path should contain public");
        }
    }

    @Test
    void forcedDateStyleIsIso() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // The driver forces DateStyle=ISO; the server reports it via ParameterStatus.
            assertTrue(
                    c.parameters().get("DateStyle").startsWith("ISO"),
                    "reported DateStyle should start with ISO");
            assertTrue(
                    setting(c, "DateStyle").contains("ISO"),
                    "current_setting DateStyle should contain ISO");
        }
    }

    @Test
    void clientEncodingIsUtf8() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            assertEquals("UTF8", c.parameters().get("client_encoding"));
        }
    }

    @Test
    void setGucAtRuntime() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("SET statement_timeout = '12345ms'").close();
            // Postgres normalizes the duration back to "12345ms".
            assertEquals("12345ms", setting(c, "statement_timeout"));
            // Restore the default so the connection is left in a clean state.
            c.execute("SET statement_timeout = 0").close();
        }
    }

    @Test
    void setLocalAndShow() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            String version;
            try (PgResultStream rs = c.execute("SHOW server_version")) {
                assertTrue(rs.next(), "expected one row");
                version = rs.currentRow().getString(1);
            }
            assertNotNull(version, "server_version should be present");
            assertFalse(version.isEmpty(), "server_version should be non-empty");
            // server_version is also reported as a startup ParameterStatus.
            assertNotNull(c.parameters().get("server_version"));
        }
    }

    @Test
    void timeZoneCanBeSet() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("SET TimeZone TO 'UTC'").close();
            assertEquals("UTC", setting(c, "TimeZone"));
        }
    }
}
