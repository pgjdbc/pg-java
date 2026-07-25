package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.protocol.message.BackendKeyData;

/**
 * Exercises the {@link CoreConnection} lifecycle against a real PostgreSQL: open/valid state,
 * idempotent close, use-after-close rejection, session reset, and the negotiated startup
 * metadata (backend key data, server parameters).
 *
 * <p>These are the reset/validate primitives an external connection pool depends on: the driver
 * ships no built-in pool (ADR-0003), so a pool layers on top of {@code isOpen()}, {@code isValid()},
 * and {@code reset()} to recycle a connection between borrowers. Each test uses a fresh connection
 * so lifecycle transitions are observed in isolation.
 */
@Timeout(60)
class ConnectionLifecycleIT extends AbstractPostgresIT {

    /** Opens a fresh connection wired to the shared container. */
    private static CoreConnection open() {
        return PgConnections.connect(connectionConfig().build());
    }

    @Test
    void openConnectionIsOpenAndValid() {
        try (CoreConnection c = open()) {
            assertTrue(c.isOpen(), "a freshly connected session is open");
            assertFalse(c.isBroken(), "a freshly connected session is not broken");
            assertTrue(c.isValid(), "a freshly connected session is valid");
        }
    }

    @Test
    void closeMakesConnectionNotOpen() {
        CoreConnection c = open();
        try {
            assertTrue(c.isOpen(), "open before close");
            c.close();
            assertFalse(c.isOpen(), "not open after close");
        } finally {
            c.close();
        }
    }

    @Test
    void doubleCloseIsIdempotent() {
        CoreConnection c = open();
        c.close();
        c.close();
        assertFalse(c.isOpen(), "still closed after a second close");
    }

    @Test
    void useAfterCloseThrows() {
        CoreConnection c = open();
        c.close();
        assertThrows(PgException.class, () -> c.execute("SELECT 1"));
    }

    @Test
    void isValidFalseAfterClose() {
        CoreConnection c = open();
        c.close();
        assertFalse(c.isValid(), "a closed connection is not valid");
    }

    @Test
    void resetClearsSessionState() {
        try (CoreConnection c = open()) {
            c.execute("SET search_path TO public").close();
            c.execute("CREATE TEMP TABLE rt(x int)").close();

            // The temp table exists before the reset.
            try (PgResultStream rs = c.execute("SELECT count(*) FROM rt")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(0L, rs.currentRow().getLong(1));
            }

            // DISCARD ALL drops temp tables and clears session GUCs.
            c.reset();

            // The temp table is gone after the reset.
            assertThrows(PgException.class, () -> {
                try (PgResultStream rs = c.execute("SELECT count(*) FROM rt")) {
                    rs.next();
                }
            });

            // The connection is still usable after the reset.
            try (PgResultStream rs = c.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void backendKeyDataIsPopulated() {
        try (CoreConnection c = open()) {
            BackendKeyData key = c.backendKeyData();
            assertNotNull(key, "startup negotiated a cancellation key");
            assertTrue(key.processId() > 0, "the backend process ID is positive");

            // The cancellation key matches the backend's own PID.
            try (PgResultStream rs = c.execute("SELECT pg_backend_pid()")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(key.processId(), rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void parametersExposesServerVersion() {
        try (CoreConnection c = open()) {
            String serverVersion = c.parameters().get("server_version");
            assertNotNull(serverVersion, "server_version is reported via ParameterStatus");
            assertFalse(serverVersion.isEmpty(), "server_version is non-empty");
        }
    }
}
