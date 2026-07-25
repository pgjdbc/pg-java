package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Reachability smoke test (C0.10): prove the driver can complete a real startup against a
 * containerized PostgreSQL over a TCP socket and round-trip a trivial query. This is the
 * first end-to-end test against an actual server (the rest of the suite uses the loopback
 * fake), so it intentionally exercises the whole connect-query-close path and nothing more.
 */
@Timeout(60)
class ReachabilityIT extends AbstractPostgresIT {

    @Test
    void connectsToRealPostgresAndReportsServerVersion() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            assertTrue(connection.isOpen(), "connection should be open after startup");
            // Every backend reports server_version; its presence confirms a real handshake.
            assertNotNull(
                    connection.parameters().get("server_version"), "server_version ParameterStatus should be present");
        }
    }

    @Test
    void selectOneRoundTrips() {
        try (CoreConnection connection =
                        PgConnections.connect(connectionConfig().build());
                PgResultStream rs = connection.execute("SELECT 1")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(1, rs.currentRow().getInt(1));
            assertFalse(rs.next(), "expected exactly one row");
            assertEquals("SELECT", rs.summary().command());
        }
    }
}
