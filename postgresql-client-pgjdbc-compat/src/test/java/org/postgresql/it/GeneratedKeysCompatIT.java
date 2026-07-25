package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * Pins the generated-keys lifecycle behaviors pgjdbc's GeneratedKeysTest asserts: closing the statement
 * closes its generated-keys result set, a new execution clears the previous keys, and an executeUpdate
 * that would return rows fails with SQLState {@code 0100E}.
 */
class GeneratedKeysCompatIT extends AbstractCompatPostgresIT {

    private static void createTable(Connection con) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute("DROP TABLE IF EXISTS genkeys");
            st.execute("CREATE TABLE genkeys (id serial PRIMARY KEY, v text)");
        }
    }

    @Test
    void closeStatementClosesGeneratedKeys() throws SQLException {
        try (Connection con = connect()) {
            createTable(con);
            Statement st = con.createStatement();
            st.executeUpdate("INSERT INTO genkeys (v) VALUES ('a')", Statement.RETURN_GENERATED_KEYS);
            ResultSet keys = st.getGeneratedKeys();
            st.close();
            assertTrue(keys.isClosed(), "closing the statement closes the generated-keys result set");
            assertThrows(SQLException.class, keys::next);
        }
    }

    @Test
    void generatedKeysEmptyWhenNotRequested() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            createTable(con);
            int count = st.executeUpdate("INSERT INTO genkeys (v) VALUES ('a')", Statement.NO_GENERATED_KEYS);
            assertEquals(1, count);
            assertFalse(st.getGeneratedKeys().next(), "NO_GENERATED_KEYS => empty generated keys");
        }
    }

    @Test
    void generatedKeysClearedOnNextExecute() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            createTable(con);
            st.executeUpdate("INSERT INTO genkeys (v) VALUES ('a')", Statement.RETURN_GENERATED_KEYS);
            assertTrue(st.getGeneratedKeys().next());
            st.executeUpdate("INSERT INTO genkeys (v) VALUES ('b')", Statement.NO_GENERATED_KEYS);
            assertFalse(st.getGeneratedKeys().next(), "the second execution clears the earlier keys");
        }
    }

    @Test
    void executeUpdateReturningRowsFailsWith0100E() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            createTable(con);
            SQLException e = assertThrows(
                    SQLException.class, () -> st.executeUpdate("INSERT INTO genkeys (v) VALUES ('a') RETURNING id"));
            assertEquals("0100E", e.getSQLState());
        }
    }
}
