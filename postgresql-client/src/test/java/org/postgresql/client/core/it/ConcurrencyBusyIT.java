package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgCopyOutStream;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises the connection-busy / single-in-flight-statement contract against a real
 * PostgreSQL (ADR-0003). A connection is pull-first (ADR-0005): {@code execute()} returns a
 * result stream and the connection is busy from that point until the stream is drained or
 * closed. While busy, starting another statement is rejected by the idle guard, which throws
 * {@link PgException} with the message
 * "connection is busy: drain or close the open result stream before the next query".
 *
 * <p>Each test uses its own fresh connection so a deliberately busy connection in one test
 * cannot bleed into another. Tests that intentionally leave a stream open still close the
 * stream or the connection so nothing leaks.
 */
@Timeout(60)
class ConcurrencyBusyIT extends AbstractPostgresIT {

    /** Opens a fresh connection wired to the shared container. */
    private static CoreConnection newConnection() {
        return PgConnections.connect(connectionConfig().build());
    }

    @Test
    void secondQueryWhileStreamOpenThrows() {
        try (CoreConnection c = newConnection()) {
            PgResultStream rs = c.execute("SELECT generate_series(1, 100)");
            try {
                // Pull one row so the stream is mid-result but not drained: the connection is busy.
                assertTrue(rs.next(), "expected at least one row");
                assertThrows(PgException.class, () -> c.execute("SELECT 1"));
            } finally {
                rs.close();
            }
        }
    }

    @Test
    void connectionReusableAfterStreamClosed() {
        try (CoreConnection c = newConnection()) {
            PgResultStream rs = c.execute("SELECT generate_series(1, 100)");
            assertTrue(rs.next(), "expected at least one row");
            rs.close();

            // Closing returned the connection to a clean, reusable state.
            try (PgResultStream again = c.execute("SELECT 42")) {
                assertTrue(again.next(), "expected one row");
                assertEquals(42, again.currentRow().getInt(1));
            }
        }
    }

    @Test
    void connectionReusableAfterFullDrain() {
        try (CoreConnection c = newConnection()) {
            int rows = 0;
            try (PgResultStream rs = c.execute("SELECT generate_series(1, 5)")) {
                while (rs.next()) {
                    rows++;
                }
            }
            assertEquals(5, rows, "expected the full series");

            // Fully iterating auto-finished the result and released the connection.
            try (PgResultStream again = c.execute("SELECT 7")) {
                assertTrue(again.next(), "expected one row");
                assertEquals(7, again.currentRow().getInt(1));
            }
        }
    }

    @Test
    void copyHoldsConnectionBusy() {
        try (CoreConnection c = newConnection()) {
            PgCopyOutStream out = c.copyOut("COPY (SELECT 1) TO STDOUT");
            try {
                // The COPY holds the connection busy until it is drained or closed.
                assertThrows(PgException.class, () -> c.execute("SELECT 1"));
            } finally {
                out.close();
            }

            // After the COPY is closed, the connection is reusable.
            try (PgResultStream rs = c.execute("SELECT 99")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(99, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void closeWhileStreamOpenIsClean() {
        CoreConnection c = newConnection();
        PgResultStream rs = c.execute("SELECT generate_series(1, 100)");
        assertTrue(rs.next(), "expected at least one row");

        // Closing the connection with a stream still open must not throw; it abandons the
        // in-flight query by dropping the socket rather than corrupting the message stream.
        assertDoesNotThrow(c::close);
        assertFalse(c.isOpen(), "connection should be closed after close()");
    }
}
