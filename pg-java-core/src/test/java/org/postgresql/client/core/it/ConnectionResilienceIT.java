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
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises {@link CoreConnection} resilience to backend termination and dropped connections
 * against a real PostgreSQL: a session whose backend is killed (via pg_terminate_backend) sees
 * its next read fail, the connection is marked broken, and further use is rejected while close()
 * stays quiet.
 *
 * <p>This is the IO/failure half of the connection contract: a socket read failure is detected
 * and surfaced as a {@code PgException}, after which the connection latches broken rather than
 * silently returning stale state (ADR-0001 blocking IO model, ADR-0003 resilience). An external
 * pool depends on this so it can discard a dead connection instead of handing it back to a
 * borrower. Each test uses a fresh connection so the failure transition is observed in isolation.
 */
@Timeout(60)
class ConnectionResilienceIT extends AbstractPostgresIT {

    /** Opens a fresh connection wired to the shared container. */
    private static CoreConnection open() {
        return PgConnections.connect(connectionConfig().build());
    }

    /** Terminates {@code pid}'s backend from {@code killer}, draining the result. */
    private static void terminate(CoreConnection killer, int pid) {
        try (PgResultStream rs = killer.execute("SELECT pg_terminate_backend(" + pid + ")")) {
            while (rs.next()) {
                // drain
            }
        }
    }

    /** Drives {@code victim} until a query fails after its backend was terminated by {@code killer}. */
    private static CoreConnection breakViaTermination(CoreConnection victim, CoreConnection killer) {
        int pid = victim.backendKeyData().processId();
        terminate(killer, pid);
        assertThrows(PgException.class, () -> {
            try (PgResultStream rs = victim.execute("SELECT 1")) {
                while (rs.next()) {
                    // drain
                }
            }
        });
        return victim;
    }

    @Test
    void terminatedBackendBreaksConnection() {
        try (CoreConnection victim = open();
                CoreConnection killer = open()) {
            int pid = victim.backendKeyData().processId();
            assertTrue(pid > 0, "the victim backend has a positive process ID");

            terminate(killer, pid);

            // The next query on the victim must fail: its backend is gone.
            assertThrows(PgException.class, () -> {
                try (PgResultStream rs = victim.execute("SELECT 1")) {
                    while (rs.next()) {
                        // drain
                    }
                }
            });

            assertTrue(victim.isBroken(), "a terminated backend marks the connection broken");
            assertFalse(victim.isOpen(), "a broken connection is not open");
        }
    }

    @Test
    void newConnectionWorksAfterPeerTerminated() {
        try (CoreConnection victim = open();
                CoreConnection killer = open()) {
            breakViaTermination(victim, killer);

            // The server itself is healthy: a brand-new connection works.
            try (CoreConnection fresh = open();
                    PgResultStream rs = fresh.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void selfTerminateErrors() {
        try (CoreConnection victim = open()) {
            // The backend cancels/terminates itself; consuming the stream surfaces the failure.
            assertThrows(PgException.class, () -> {
                try (PgResultStream rs = victim.execute("SELECT pg_terminate_backend(pg_backend_pid())")) {
                    while (rs.next()) {
                        // drain
                    }
                }
            });

            assertFalse(victim.isOpen(), "a self-terminated connection is not open");
        }
    }

    @Test
    void brokenConnectionRejectsFurtherUse() {
        try (CoreConnection victim = open();
                CoreConnection killer = open()) {
            breakViaTermination(victim, killer);

            // The broken/closed guard rejects any further use.
            assertThrows(PgException.class, () -> victim.execute("SELECT 1"));
        }
    }

    @Test
    void closeOnBrokenConnectionIsQuiet() {
        CoreConnection killer = open();
        try {
            CoreConnection victim = open();
            breakViaTermination(victim, killer);

            // close() is best-effort: it drops the socket without throwing on a broken connection.
            assertDoesNotThrow(victim::close);
            assertFalse(victim.isOpen(), "a closed connection is not open");
        } finally {
            killer.close();
        }
    }

    @Test
    void isValidReturnsFalseForBrokenConnection() {
        try (CoreConnection victim = open();
                CoreConnection killer = open()) {
            breakViaTermination(victim, killer);

            // isValid runs SELECT 1 and catches the failure, reporting the connection as dead.
            assertFalse(victim.isValid(), "a broken connection is not valid");
        }
    }
}
