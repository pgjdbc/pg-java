package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import org.junit.jupiter.api.Test;

/**
 * CallableStatement over PostgreSQL functions against a real server (C23.16; first functional
 * coverage, analysis-005). {@code {call fn(...)}} runs as {@code SELECT * FROM fn(...)} with the IN
 * and INOUT arguments; OUT/INOUT values read back from the single output row, the j-th registered
 * OUT parameter mapping to the j-th result column. Functions live in {@code pg_temp}, so each test
 * connection cleans up after itself.
 *
 * <p>The SQL function bodies reference parameters positionally ({@code $n}, numbered across all
 * declared parameters including OUT): by-name references only parse on 9.2+ servers, and the
 * subject here is the CallableStatement machinery, not the function language.
 */
class CallableStatementIT extends AbstractJdbcPostgresIT {

    private static void define(Connection conn, String createFunction) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute(createFunction);
        }
    }
    /**
     * executeUpdate on a call. PostgreSQL returns OUT values as a result row, so the inherited
     * "you used the wrong method" rule would reject every call made this way -- which is how ported
     * code that ignores the return value writes it.
     */
    @Test
    void executeUpdateRunsACallAndKeepsItsOutValues() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE OR REPLACE FUNCTION cs_double(IN a int, OUT b int)"
                        + " AS 'SELECT $1 * 2' LANGUAGE sql");
            }
            try (CallableStatement call = con.prepareCall("{call cs_double(?)}")) {
                call.setInt(1, 21);
                call.registerOutParameter(2, Types.INTEGER);
                assertEquals(0, call.executeUpdate(), "a call updates nothing the caller can count");
                assertEquals(42, call.getInt(2), "the OUT value survives executeUpdate");
            } finally {
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("DROP FUNCTION IF EXISTS cs_double(int)");
                }
            }
        }
    }

    /** A plain prepared statement is unaffected: a result set still means the wrong method. */
    @Test
    void executeUpdateStillRejectsAQueryOnAPlainStatement() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT 1")) {
            assertThrows(SQLException.class, ps::executeUpdate);
        }
    }

    @Test
    void outParametersMapToResultColumnsByRegistrationOrder() throws Exception {
        try (Connection conn = connect()) {
            define(
                    conn,
                    "create function pg_temp.fn_multi(in a int, out twice int, out label text) "
                            + "as $$ select $1 * 2, 'v' || $1 $$ language sql");
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_multi(?, ?, ?)}")) {
                call.setInt(1, 21);
                call.registerOutParameter(2, Types.INTEGER);
                call.registerOutParameter(3, Types.VARCHAR);
                call.execute();
                assertEquals(42, call.getInt(2));
                assertEquals("v21", call.getString(3));
                assertFalse(call.wasNull());
                // Output accessors also resolve by result-column label.
                assertEquals("v21", call.getString("label"));
                assertEquals(42, call.getInt("twice"));
            }
        }
    }

    @Test
    void inoutParameterSendsItsInputValue() throws Exception { // analysis-005 F1 end-to-end
        try (Connection conn = connect()) {
            define(conn, "create function pg_temp.fn_double(inout x int) as $$ select $1 * 2 $$ language sql");
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_double(?)}")) {
                call.setInt(1, 21);
                call.registerOutParameter(1, Types.INTEGER);
                call.execute();
                assertEquals(42, call.getInt(1));
            }
        }
    }

    @Test
    void mixedInInoutAndOutParametersBindAndReadInOrder() throws Exception {
        try (Connection conn = connect()) {
            define(
                    conn,
                    "create function pg_temp.fn_mix(in a int, inout b int, out c int) "
                            + "as $$ select $1 + $2, $1 * $2 $$ language sql");
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_mix(?, ?, ?)}")) {
                call.setInt(1, 3);
                call.setInt(2, 4);
                call.registerOutParameter(2, Types.INTEGER);
                call.registerOutParameter(3, Types.INTEGER);
                call.execute();
                assertEquals(7, call.getInt(2)); // b := a + b
                assertEquals(12, call.getInt(3)); // c := a * b
            }
        }
    }

    @Test
    void returnValueFormBindsTheFirstParameterToTheResult() throws Exception {
        try (Connection conn = connect()) {
            define(conn, "create function pg_temp.fn_inc(a int) returns int as $$ select $1 + 1 $$ language sql");
            try (CallableStatement call = conn.prepareCall("{? = call pg_temp.fn_inc(?)}")) {
                call.registerOutParameter(1, Types.INTEGER);
                call.setInt(2, 41);
                call.execute();
                assertEquals(42, call.getInt(1));
            }
        }
    }

    @Test
    void nullOutValueReportsWasNull() throws Exception {
        try (Connection conn = connect()) {
            define(conn, "create function pg_temp.fn_null(out v text) as $$ select null::text $$ language sql");
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_null(?)}")) {
                call.registerOutParameter(1, Types.VARCHAR);
                call.execute();
                assertNull(call.getString(1));
                assertTrue(call.wasNull());
            }
        }
    }

    @Test
    void reExecutionRebindsAndRereadsTheOutputRow() throws Exception {
        try (Connection conn = connect()) {
            define(conn, "create function pg_temp.fn_neg(inout x int) as $$ select -$1 $$ language sql");
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_neg(?)}")) {
                call.registerOutParameter(1, Types.INTEGER);
                call.setInt(1, 5);
                call.execute();
                assertEquals(-5, call.getInt(1));
                call.setInt(1, -8);
                call.execute();
                assertEquals(8, call.getInt(1));
            }
        }
    }
}
