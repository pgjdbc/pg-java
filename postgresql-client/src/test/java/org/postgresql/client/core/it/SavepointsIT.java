package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.Autosave;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises savepoint control on a real PostgreSQL: establishing, rolling back to, and
 * releasing named savepoints inside an explicit transaction, plus the {@code Autosave.ALWAYS}
 * model where the driver brackets each statement with an internal savepoint so a single failed
 * statement does not abort the whole transaction (ADR-0007, ADR-0003).
 *
 * <p>Each test opens a fresh connection so transaction and autosave state never leak between
 * cases. Temp tables are created while still in autocommit, then the test switches autocommit
 * off to drive the savepoint logic.
 */
@Timeout(60)
class SavepointsIT extends AbstractPostgresIT {

    /** Opens a fresh connection with the default (NEVER) autosave mode. */
    private static CoreConnection open() {
        return PgConnections.connect(connectionConfig().build());
    }

    /** Creates an empty single-column temp table on {@code c} (run while in autocommit). */
    private static void createTempTable(CoreConnection c) {
        try (PgResultStream ignored = c.execute("CREATE TEMP TABLE sp_t (v text)")) {
            // DDL has no rows; closing releases the connection
        }
    }

    /** Inserts a single text value into the temp table. */
    private static void insert(CoreConnection c, String value) {
        try (PgResultStream ignored = c.execute("INSERT INTO sp_t (v) VALUES ('" + value + "')")) {
            // command completes; closing releases the connection
        }
    }

    /** Returns the number of rows in the temp table. */
    private static long count(CoreConnection c) {
        try (PgResultStream rs = c.execute("SELECT count(*) FROM sp_t")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1);
        }
    }

    /** Returns the single text value in the temp table (fails if not exactly one row). */
    private static String onlyValue(CoreConnection c) {
        try (PgResultStream rs = c.execute("SELECT v FROM sp_t")) {
            assertTrue(rs.next(), "expected one row");
            String value = rs.currentRow().get(1, String.class);
            assertTrue(!rs.next(), "expected exactly one row");
            return value;
        }
    }

    @Test
    void rollbackToSavepointDiscardsLaterWork() {
        try (CoreConnection c = open()) {
            createTempTable(c);
            c.setAutoCommit(false);
            insert(c, "A");
            c.savepoint("sp1");
            insert(c, "B");
            c.rollbackToSavepoint("sp1");
            c.commit();
            assertEquals(1L, count(c));
            assertEquals("A", onlyValue(c));
        }
    }

    @Test
    void releaseSavepointKeepsWork() {
        try (CoreConnection c = open()) {
            createTempTable(c);
            c.setAutoCommit(false);
            insert(c, "A");
            c.savepoint("sp1");
            insert(c, "B");
            c.releaseSavepoint("sp1");
            c.commit();
            assertEquals(2L, count(c));
        }
    }

    @Test
    void nestedSavepoints() {
        try (CoreConnection c = open()) {
            createTempTable(c);
            c.setAutoCommit(false);
            insert(c, "A");
            c.savepoint("s1");
            insert(c, "B");
            c.savepoint("s2");
            insert(c, "C");
            c.rollbackToSavepoint("s1");
            c.commit();
            assertEquals(1L, count(c));
            assertEquals("A", onlyValue(c));
        }
    }

    @Test
    void autosaveAlwaysSurvivesStatementError() {
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().autosave(Autosave.ALWAYS).build())) {
            createTempTable(c);
            c.setAutoCommit(false);
            insert(c, "A");
            // The failing statement aborts only itself; autosave rolls back to the per-statement
            // savepoint so the transaction stays usable.
            assertThrows(PgException.class, () -> c.execute("SELECT 1/0").close());
            insert(c, "B");
            c.commit();
            assertEquals(2L, count(c));
        }
    }

    @Test
    void autosaveAlwaysDoesNotSavepointTheTransactionsFirstStatement() {
        // SET TRANSACTION ISOLATION LEVEL must be the transaction's first statement and must not
        // run in a subtransaction, so no autosave savepoint may precede it (pgjdbc #3307).
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().autosave(Autosave.ALWAYS).build())) {
            createTempTable(c);
            c.setAutoCommit(false);
            c.execute("SET TRANSACTION ISOLATION LEVEL SERIALIZABLE").close();
            insert(c, "A");
            c.commit();
            assertEquals(1L, count(c));
        }
    }

    @Test
    void autosaveAlwaysRecoversWhenTheFirstStatementFails() {
        // The first statement runs without a savepoint (nothing to protect); its failure aborts an
        // empty transaction, which recovery rolls back outright so the next statement proceeds.
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().autosave(Autosave.ALWAYS).build())) {
            createTempTable(c);
            c.setAutoCommit(false);
            assertThrows(PgException.class, () -> c.execute("SELECT 1/0").close());
            insert(c, "A");
            c.commit();
            assertEquals(1L, count(c));
        }
    }
}
