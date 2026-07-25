package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgDataException;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgIntegrityConstraintException;
import org.postgresql.client.core.PgResultStream;

/**
 * Verifies that a multi-statement simple query whose trailing statement fails surfaces the server
 * error to the caller instead of silently reporting success (analysis-004 F1). The whole implicit
 * transaction rolls back server-side, so the driver must not swallow the trailing
 * {@code ErrorResponse} while draining to {@code ReadyForQuery}.
 */
@Timeout(60)
class MultiStatementErrorIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    @Test
    void trailingConstraintViolationThrowsAndRollsBack() {
        connection.execute("CREATE TEMP TABLE ms_err (id int PRIMARY KEY)").close();
        PgException ex = assertThrows(PgIntegrityConstraintException.class, () -> connection
                .execute("INSERT INTO ms_err VALUES (1); INSERT INTO ms_err VALUES (1)")
                .close());
        assertEquals("23505", ex.sqlState());
        // The implicit transaction rolled back both statements: the first INSERT must be gone too.
        try (PgResultStream rs = connection.execute("SELECT count(*) FROM ms_err")) {
            assertTrue(rs.next());
            assertEquals(0, rs.currentRow().getInt(1));
        }
    }

    @Test
    void trailingErrorAfterRowsThrowsFromNext() {
        PgResultStream rs = connection.execute("SELECT 1; SELECT 1/0");
        assertTrue(rs.next());
        assertEquals(1, rs.currentRow().getInt(1));
        PgException ex = assertThrows(PgDataException.class, rs::next);
        assertEquals("22012", ex.sqlState());
        rs.close(); // idempotent: no second throw
        // Connection stays usable after the drained error.
        try (PgResultStream again = connection.execute("SELECT 2")) {
            assertTrue(again.next());
            assertEquals(2, again.currentRow().getInt(1));
        }
    }
}
