package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code Statement.setQueryTimeout} aborts a query via core's out-of-band cancel (N1.2). The timer
 * is armed before the request is sent (analysis-004 F8), so it covers both a query blocked before
 * its first row (a bare {@code pg_sleep} -- the primary case) and later fetches of a streamed
 * result. A generous timeout on a quick query must NOT trip.
 */
class QueryTimeoutIT extends AbstractJdbcPostgresIT {

    @Test
    void queryTimeoutCancelsAQueryBlockedBeforeFirstRow() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.setQueryTimeout(1);
            // The server flushes RowDescription early, so executeQuery returns; the query then
            // blocks producing its first row (pg_sleep) and the timer -- armed before the request
            // was sent -- cancels it, surfacing 57014 from next().
            SQLException error = assertThrows(SQLException.class, () -> {
                try (ResultSet rs = st.executeQuery("select pg_sleep(30)")) {
                    while (rs.next()) {
                        // the first fetch blocks in pg_sleep and is cancelled by the timer
                    }
                }
            });
            assertEquals("57014", error.getSQLState(), "expected query_canceled");
        }
    }

    @Test
    void queryTimeoutCancelsAStreamingQuery() throws Exception {
        try (Connection conn = connect();
                PreparedStatement ps = conn.prepareStatement(
                        "select pg_sleep(case when i = 0 then 0 else 3 end) from generate_series(0, 100) i")) {
            ps.setFetchSize(1);
            ps.setQueryTimeout(1); // 1s; later rows sleep 3s each
            SQLException error = assertThrows(SQLException.class, () -> {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        // row 0 is instant; the next fetch blocks and is cancelled by the timer
                    }
                }
            });
            assertEquals("57014", error.getSQLState(), "expected query_canceled");
        }
    }

    @Test
    void generousTimeoutDoesNotTripAQuickQuery() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.setQueryTimeout(30);
            try (ResultSet rs = st.executeQuery("select 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }
}
