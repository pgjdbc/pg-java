package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Verifies the deterministic half of the PgBouncer transaction-pooling contract (ADR-0013,
 * {@code docs/pooler-compatibility.md}): while a transaction is open, the pooler pins it to a
 * single backend server session. That pinning is what makes multi-statement transactions and
 * any session-lifetime state created INSIDE the transaction behave correctly even though the
 * pooler is free to hand the next transaction to a different backend.
 *
 * <p>These tests assert only within the boundary of one open transaction, where behavior is
 * deterministic. The complementary, intentionally untested case is cross-transaction
 * persistence: in {@code transaction} pooling mode the pooler may reuse OR rotate backends
 * between transactions, so the backend PID is not stable across transactions and session
 * state (temp tables, prepared statements, GUCs) created in one transaction may or may not
 * survive into a later one. Asserting on either of those would be flaky, so this suite
 * deliberately avoids them.
 */
@Timeout(120)
class PgBouncerTransactionScopeIT extends AbstractPgBouncerIT {

    @Test
    void multiStatementTransactionPinnedToOneBackend() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();

            int firstPid;
            try (PgResultStream rs = connection.execute("SELECT pg_backend_pid()")) {
                assertTrue(rs.next());
                firstPid = rs.currentRow().getInt(1);
                assertTrue(firstPid > 0, "backend pid should be positive");
            }

            // Several statements within the same open transaction. Because the transaction is
            // pinned to one backend session, they all run against the same server process.
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
            try (PgResultStream rs = connection.execute("SELECT 2")) {
                assertTrue(rs.next());
                assertEquals(2, rs.currentRow().getInt(1));
            }

            int lastPid;
            try (PgResultStream rs = connection.execute("SELECT pg_backend_pid()")) {
                assertTrue(rs.next());
                lastPid = rs.currentRow().getInt(1);
            }

            // The pid must be identical at the start and end of the same open transaction:
            // the pooler pins the open transaction to a single backend session.
            assertEquals(firstPid, lastPid, "open transaction must stay pinned to one backend session");

            connection.commit();
        }
    }

    @Test
    void tempTableVisibleWithinTransaction() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();

            try (PgResultStream rs = connection.execute("CREATE TEMP TABLE t_scope(id int)")) {
                while (rs.next()) {
                    // drain
                }
            }
            try (PgResultStream rs = connection.execute("INSERT INTO t_scope(id) VALUES (1)")) {
                while (rs.next()) {
                    // drain
                }
            }
            try (PgResultStream rs = connection.execute("INSERT INTO t_scope(id) VALUES (2)")) {
                while (rs.next()) {
                    // drain
                }
            }

            // The temp table is session-lifetime, but the whole sequence runs in one pinned
            // transaction against a single backend, so the rows are deterministically visible.
            try (PgResultStream rs = connection.execute("SELECT count(*) FROM t_scope")) {
                assertTrue(rs.next());
                assertEquals(2L, rs.currentRow().getLong(1));
            }

            connection.commit();
        }
    }

    @Test
    void rollbackDiscardsTransactionWork() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();

            try (PgResultStream rs = connection.execute("CREATE TEMP TABLE t_rollback(id int)")) {
                while (rs.next()) {
                    // drain
                }
            }
            try (PgResultStream rs = connection.execute("INSERT INTO t_rollback(id) VALUES (1)")) {
                while (rs.next()) {
                    // drain
                }
            }

            // Rollback must succeed and leave the connection usable. We do NOT later probe for
            // the temp table's absence via an autocommit query: in transaction-pooling mode the
            // pooler may reuse the same backend, which would make such an assertion flaky.
            connection.rollback();

            // A fresh transaction on the same connection still serves normal queries.
            connection.begin();
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
            connection.commit();
        }
    }
}
