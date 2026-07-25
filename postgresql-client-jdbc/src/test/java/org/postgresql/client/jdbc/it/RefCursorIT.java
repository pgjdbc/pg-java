package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A {@code refcursor} OUT parameter reads back as a {@link ResultSet} that fetches the server-side
 * cursor's rows (mirrors pgjdbc's {@code RefCursorFetchTest}). The ResultSet is materialized at
 * execute time -- while the cursor is still valid -- by running {@code FETCH ALL IN "<name>"} and
 * buffering every row, so it survives a commit that drops the cursor. Refcursors require an open
 * transaction, so every test turns autocommit off.
 */
class RefCursorIT extends AbstractJdbcPostgresIT {

    /** A plpgsql function whose OUT refcursor iterates 1..n (empty when n is 0). */
    private static void defineCursorFn(Connection conn) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute("create function pg_temp.fn_cursor(out c refcursor, in n int) as $$ "
                    + "begin open c for select g from generate_series(1, n) g order by g; end $$ "
                    + "language plpgsql");
        }
    }

    private static List<Integer> drain(ResultSet rs) throws SQLException {
        List<Integer> values = new ArrayList<>();
        while (rs.next()) {
            values.add(rs.getInt(1));
        }
        return values;
    }

    @Test
    void refCursorOutParameterReadsAsAResultSet() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            defineCursorFn(conn);
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_cursor(?, ?)}")) {
                call.registerOutParameter(1, Types.REF_CURSOR);
                call.setInt(2, 3);
                call.execute();
                try (ResultSet rs = (ResultSet) call.getObject(1)) {
                    assertEquals(List.of(1, 2, 3), drain(rs));
                }
            }
        }
    }

    @Test
    void refCursorResultSetSurvivesACommitAfterExecute() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            defineCursorFn(conn);
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_cursor(?, ?)}")) {
                call.registerOutParameter(1, Types.REF_CURSOR);
                call.setInt(2, 5);
                call.execute();
                conn.commit(); // drops the server-side cursor; rows were buffered at execute time
                try (ResultSet rs = (ResultSet) call.getObject(1)) {
                    assertEquals(List.of(1, 2, 3, 4, 5), drain(rs));
                }
            }
        }
    }

    @Test
    void emptyRefCursorReadsAsAnEmptyResultSet() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            defineCursorFn(conn);
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_cursor(?, ?)}")) {
                call.registerOutParameter(1, Types.REF_CURSOR);
                call.setInt(2, 0);
                call.execute();
                try (ResultSet rs = (ResultSet) call.getObject(1)) {
                    assertFalse(rs.next());
                }
            }
        }
    }

    @Test
    void getObjectWithResultSetTypeReturnsTheCursor() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            defineCursorFn(conn);
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_cursor(?, ?)}")) {
                call.registerOutParameter(1, Types.REF_CURSOR);
                call.setInt(2, 2);
                call.execute();
                try (ResultSet rs = call.getObject(1, ResultSet.class)) {
                    assertEquals(List.of(1, 2), drain(rs));
                }
            }
        }
    }

    @Test
    void getObjectToAnUnsupportedTypeThrows() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            defineCursorFn(conn);
            try (CallableStatement call = conn.prepareCall("{call pg_temp.fn_cursor(?, ?)}")) {
                call.registerOutParameter(1, Types.REF_CURSOR);
                call.setInt(2, 1);
                call.execute();
                // A refcursor is a ResultSet; converting to ResultSetMetaData is unsupported and must
                // surface as a SQLException, not a raw ClassCastException.
                assertThrows(SQLException.class, () -> call.getObject(1, ResultSetMetaData.class));
            }
        }
    }
}
