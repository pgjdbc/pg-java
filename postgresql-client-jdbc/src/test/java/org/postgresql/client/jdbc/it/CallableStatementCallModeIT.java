package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * {@code escapeSyntaxCallMode} against a real server (N3.9). A PostgreSQL procedure cannot be
 * selected from, so {@code {call p(...)}} has to become {@code CALL p(...)}; nothing in the escape
 * says which routine kind is meant, which is why the choice is a connection property.
 *
 * <p>Procedures need PostgreSQL 11+, and an OUT (as opposed to INOUT) procedure parameter needs
 * 14+, so those cases carry the matching version assumption.
 */
class CallableStatementCallModeIT extends AbstractJdbcPostgresIT {

    /** A connection with an explicit {@code escapeSyntaxCallMode}. */
    private static Connection connectWithCallMode(String mode) throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", pgUser());
        props.setProperty("password", pgPassword());
        props.setProperty("sslmode", "disable");
        props.setProperty("allowUnencryptedPasswordAuth", "true");
        props.setProperty("escapeSyntaxCallMode", mode);
        return DriverManager.getConnection(jdbcUrl(), props);
    }

    private static void define(Connection con, String ddl) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute(ddl);
        }
    }

    /** The reason the property exists: a procedure cannot be reached through SELECT. */
    @Test
    void theDefaultSelectModeCannotCallAProcedure() throws SQLException {
        assumeServerAtLeast("CREATE PROCEDURE", 11, 0);
        try (Connection con = connect()) {
            define(
                    con,
                    "CREATE OR REPLACE PROCEDURE csm_touch(INOUT a int)"
                            + " LANGUAGE plpgsql AS $$ BEGIN a := a + 1; END $$");
            try (CallableStatement call = con.prepareCall("{call csm_touch(?)}")) {
                call.setInt(1, 1);
                call.registerOutParameter(1, Types.INTEGER);
                assertThrows(SQLException.class, call::execute, "SELECT * FROM <procedure> is not valid SQL");
            }
        }
    }

    @Test
    void callIfNoReturnCallsAProcedureAndReadsItsInoutValue() throws SQLException {
        assumeServerAtLeast("CREATE PROCEDURE", 11, 0);
        try (Connection con = connectWithCallMode("callIfNoReturn")) {
            define(
                    con,
                    "CREATE OR REPLACE PROCEDURE csm_double(INOUT a int)"
                            + " LANGUAGE plpgsql AS $$ BEGIN a := a * 2; END $$");
            try (CallableStatement call = con.prepareCall("{call csm_double(?)}")) {
                call.setInt(1, 21);
                call.registerOutParameter(1, Types.INTEGER);
                call.execute();
                assertEquals(42, call.getInt(1));
            }
        }
    }

    /** Two parameters, so the parameter-to-output-column mapping is actually exercised. */
    @Test
    void callReadsSeveralInoutValuesInDeclarationOrder() throws SQLException {
        assumeServerAtLeast("CREATE PROCEDURE", 11, 0);
        try (Connection con = connectWithCallMode("call")) {
            define(
                    con,
                    "CREATE OR REPLACE PROCEDURE csm_swap(INOUT a int, INOUT b int)"
                            + " LANGUAGE plpgsql AS $$ DECLARE t int; BEGIN t := a; a := b; b := t; END $$");
            try (CallableStatement call = con.prepareCall("{call csm_swap(?, ?)}")) {
                call.setInt(1, 1);
                call.setInt(2, 2);
                call.registerOutParameter(1, Types.INTEGER);
                call.registerOutParameter(2, Types.INTEGER);
                call.execute();
                assertEquals(2, call.getInt(1));
                assertEquals(1, call.getInt(2));
            }
        }
    }

    /**
     * An OUT-only parameter: CALL still takes an argument for it, which the driver sends as NULL
     * and the server does not evaluate.
     */
    @Test
    void callSendsAnOutOnlyParameterAndReadsItBack() throws SQLException {
        assumeServerAtLeast("a procedure with an OUT parameter", 14, 0);
        try (Connection con = connectWithCallMode("callIfNoReturn")) {
            define(
                    con,
                    "CREATE OR REPLACE PROCEDURE csm_split(IN n int, OUT half int, OUT rest int)"
                            + " LANGUAGE plpgsql AS $$ BEGIN half := n / 2; rest := n - (n / 2); END $$");
            try (CallableStatement call = con.prepareCall("{call csm_split(?, ?, ?)}")) {
                call.setInt(1, 7);
                call.registerOutParameter(2, Types.INTEGER);
                call.registerOutParameter(3, Types.INTEGER);
                call.execute();
                assertEquals(3, call.getInt(2));
                assertEquals(4, call.getInt(3));
            }
        }
    }

    /** A procedure with no outputs produces no row, so execute reports no result set. */
    @Test
    void callWithNoOutputsProducesNoResultSet() throws SQLException {
        assumeServerAtLeast("CREATE PROCEDURE", 11, 0);
        try (Connection con = connectWithCallMode("callIfNoReturn")) {
            define(con, "CREATE TABLE IF NOT EXISTS csm_log(id int)");
            define(
                    con,
                    "CREATE OR REPLACE PROCEDURE csm_insert(IN n int)"
                            + " LANGUAGE plpgsql AS $$ BEGIN INSERT INTO csm_log VALUES (n); END $$");
            try (CallableStatement call = con.prepareCall("{call csm_insert(?)}")) {
                call.setInt(1, 5);
                assertFalse(call.execute(), "a procedure with no output parameters returns no row");
                assertEquals(0, call.executeUpdate(), "a call updates nothing the caller can count");
            }
            try (Statement st = con.createStatement();
                    var rs = st.executeQuery("SELECT count(*) FROM csm_log WHERE id = 5")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1), "the call ran once per execute");
            }
            define(con, "DROP TABLE csm_log");
        }
    }

    /**
     * callIfNoReturn leaves the {@code {? = call f(?)}} form on SELECT, because a procedure has no
     * return value: a function keeps working on the same connection.
     */
    @Test
    void callIfNoReturnStillSelectsForTheReturnForm() throws SQLException {
        try (Connection con = connectWithCallMode("callIfNoReturn")) {
            define(con, "CREATE OR REPLACE FUNCTION csm_triple(int) RETURNS int" + " AS 'SELECT $1 * 3' LANGUAGE sql");
            try (CallableStatement call = con.prepareCall("{? = call csm_triple(?)}")) {
                call.registerOutParameter(1, Types.INTEGER);
                call.setInt(2, 14);
                call.execute();
                assertEquals(42, call.getInt(1));
            }
        }
    }

    /** The mode is per connection, so a function call on a select-mode connection is unaffected. */
    @Test
    void selectModeStillCallsFunctions() throws SQLException {
        try (Connection con = connect()) {
            define(con, "CREATE OR REPLACE FUNCTION csm_negate(IN a int, OUT b int)" + " AS 'SELECT -$1' LANGUAGE sql");
            try (CallableStatement call = con.prepareCall("{call csm_negate(?)}")) {
                call.setInt(1, 5);
                call.registerOutParameter(2, Types.INTEGER);
                call.execute();
                assertEquals(-5, call.getInt(2));
            }
        }
    }
}
