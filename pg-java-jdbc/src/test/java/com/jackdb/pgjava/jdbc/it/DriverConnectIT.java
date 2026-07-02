package com.jackdb.pgjava.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/** The pg-java JDBC driver connects via DriverManager and runs a trivial query end to end (N3.6). */
class DriverConnectIT extends AbstractJdbcPostgresIT {

    @Test
    void connectsAndRunsSelectOne() throws Exception {
        try (Connection conn = connect()) {
            assertTrue(conn.isValid(2));
            assertTrue(conn.getAutoCommit());
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void isValidRejectsNegativeTimeout() throws Exception {
        try (Connection conn = connect()) {
            assertThrows(SQLException.class, () -> conn.isValid(-1));
        }
    }

    @Test
    void isValidHonorsTimeoutAndZeroIsUnbounded() throws Exception {
        try (Connection conn = connect()) {
            // A positive timeout is now threaded into the bounded core read (F17).
            assertTrue(conn.isValid(2));
            // 0 means "no timeout applied" per the JDBC contract.
            assertTrue(conn.isValid(0));
        }
    }
}
