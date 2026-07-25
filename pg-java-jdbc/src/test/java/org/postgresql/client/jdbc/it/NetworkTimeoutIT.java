package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/** {@code Connection.setNetworkTimeout} aborts a read that outlives the timeout (N1.2). */
class NetworkTimeoutIT extends AbstractJdbcPostgresIT {

    @Test
    void networkTimeoutAbortsALongRunningRead() throws Exception {
        try (Connection conn = connect()) {
            conn.setNetworkTimeout(Runnable::run, 500); // 0.5s SO_TIMEOUT
            try (Statement st = conn.createStatement()) {
                // The server sleeps for 3s; the read must time out well before that.
                assertThrows(SQLException.class, () -> st.execute("select pg_sleep(3)"));
            }
        }
    }
}
