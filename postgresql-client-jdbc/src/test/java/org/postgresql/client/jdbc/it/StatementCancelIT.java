package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code Statement.cancel()} targets the query in flight, and is a no-op when nothing is running.
 * A connection-level {@code CancelRequest} carries no query identity, so a cancel sent while the
 * connection is idle would be delivered to whatever query starts next and abort it with 57014 --
 * pgjdbc's {@code MiscTest.singleThreadCancel} exercises exactly that (cancel after each completed
 * query, in a loop). The guard must not disable real cancellation either, so both directions are
 * covered here.
 */
class StatementCancelIT extends AbstractJdbcPostgresIT {

    @Test
    void cancelAfterEachCompletedQueryDoesNotCancelTheNext() throws Exception {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            for (int i = 0; i < 200; i++) {
                try (ResultSet rs = stmt.executeQuery("SELECT 1")) {
                    assertTrue(rs.next());
                }
                stmt.cancel(); // idle here: must be a no-op, not a cancel that hits the next SELECT
            }
        }
    }

    @Test
    void cancelWhileAQueryRunsAbortsIt() throws Exception {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Thread canceller = new Thread(() -> {
                try {
                    Thread.sleep(300); // let the query get in flight, then cancel it
                    stmt.cancel();
                } catch (InterruptedException | SQLException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            canceller.start();
            SQLException e = assertThrows(SQLException.class, () -> stmt.executeQuery("select pg_sleep(10)"));
            assertEquals("57014", e.getSQLState(), "expected query_canceled");
            canceller.join();
        }
    }
}
