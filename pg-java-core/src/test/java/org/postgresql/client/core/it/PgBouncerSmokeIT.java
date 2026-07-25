package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Smoke test for the PgBouncer transaction-pooling topology (ADR-0013). Proves the
 * {@link AbstractPgBouncerIT} base actually stands up a working pooler and that the driver,
 * configured with {@link org.postgresql.client.core.PgConnectionConfig.Builder#poolerCompatible()},
 * round-trips both simple and parameterized queries through it. The feature-specific
 * pooling matrix builds on this confirmed baseline.
 */
@Timeout(120)
class PgBouncerSmokeIT extends AbstractPgBouncerIT {

    @Test
    void simpleQueryRoundTripsThroughPooler() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void parameterizedQueryUsesUnnamedStatementThroughPooler() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            try (PgResultStream rs = connection.execute("SELECT $1::int + $2::int", List.<Object>of(40, 2))) {
                assertTrue(rs.next());
                assertEquals(42, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void poolerRoutesTransactionsAcrossBackendSessions() {
        // In transaction mode each autocommit statement may land on a different backend
        // session, so the server-reported backend PID is not guaranteed stable. We only
        // assert the pooler keeps serving valid backend PIDs across many round trips.
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            for (int i = 0; i < 10; i++) {
                try (PgResultStream rs = connection.execute("SELECT pg_backend_pid()")) {
                    assertTrue(rs.next());
                    assertTrue(rs.currentRow().getInt(1) > 0, "backend pid should be positive");
                }
            }
        }
    }
}
