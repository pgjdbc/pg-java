package com.jackdb.pgjava.jdbc.it;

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
 * {@code Statement.setQueryTimeout} aborts a query via core's out-of-band cancel (N1.2). A streamed
 * prepared statement (fetchSize) yields the first row instantly -- so the timer arms after priming --
 * then later fetches block on {@code pg_sleep}, which the timer cancels (SQLSTATE 57014). A generous
 * timeout on a quick query must NOT trip.
 */
class QueryTimeoutIT extends AbstractJdbcPostgresIT {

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
