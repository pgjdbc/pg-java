package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Demonstrates the supported runtime-parameter (GUC) pattern under PgBouncer transaction
 * pooling (ADR-0013, {@code docs/pooler-compatibility.md}). In transaction-pooling mode a
 * backend session is pinned to a client only for the duration of a single transaction; the
 * next transaction may be served by a different backend. That routing makes session-level
 * state unreliable across separate autocommit statements.
 *
 * <p>The deterministic, pooler-safe idiom is {@code SET LOCAL}: it changes a GUC only for the
 * remainder of the current transaction, which is pinned to one backend, and Postgres resets it
 * automatically at COMMIT or ROLLBACK. These tests assert exactly that contract -- a value set
 * with {@code SET LOCAL} is honored for the rest of its transaction, and never escapes it.
 *
 * <p>By contrast, relying on a plain session-level {@code SET} (without {@code LOCAL}) to persist
 * across separate autocommit statements is NOT safe under transaction pooling: whether the next
 * statement observes the prior value depends on backend reuse, which is non-deterministic. That
 * behavior is intentionally NOT asserted here; only the {@code SET LOCAL} contract is.
 */
@Timeout(120)
class PgBouncerSessionGucIT extends AbstractPgBouncerIT {

    /** Reads a GUC back from the server via current_setting (the authoritative value). */
    private static String setting(CoreConnection c, String name) {
        try (PgResultStream rs = c.execute("SELECT current_setting('" + name + "')")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void setLocalHonoredWithinTransaction() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            c.begin();
            try {
                // statement_timeout defaults to '0'; use a distinctive value so the read-back is
                // meaningful. Postgres normalizes the duration text back to "12345ms".
                c.execute("SET LOCAL statement_timeout = '12345ms'").close();
                assertEquals("12345ms", setting(c, "statement_timeout"));
                c.commit();
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    @Test
    void setLocalScopedToTransaction() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            // First transaction: SET LOCAL a distinctive value and confirm it is honored here.
            c.begin();
            try {
                c.execute("SET LOCAL statement_timeout = '12345ms'").close();
                assertEquals("12345ms", setting(c, "statement_timeout"));
                c.commit();
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }

            // Second transaction: SET LOCAL is reset at the prior COMMIT, so the distinctive
            // value must not survive. This holds regardless of which backend serves this
            // transaction, because SET LOCAL never escapes the transaction that set it. The
            // server default for statement_timeout is the stable, well-known "0".
            c.begin();
            try {
                assertNotEquals("12345ms", setting(c, "statement_timeout"));
                c.commit();
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    @Test
    void gucSetAndReadInSameTransaction() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            c.begin();
            try {
                // A second, independent GUC exercised with the same pinned-transaction pattern.
                // The list is unquoted: quoting the whole thing as one string only parses as a
                // schema list on newer servers, while the bare form works everywhere.
                c.execute("SET LOCAL search_path = pg_catalog, public").close();
                String searchPath = setting(c, "search_path");
                assertTrue(searchPath.contains("pg_catalog"), "search_path should contain pg_catalog");
                assertTrue(searchPath.contains("public"), "search_path should contain public");
                c.commit();
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }
}
