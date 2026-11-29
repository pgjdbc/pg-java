package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.postgresql.PGResultSetMetaData;
import org.postgresql.core.BaseConnection;

/**
 * The compat layer's own catalog lookups must not run an {@code =(oid, int4)} operator that a
 * search_path schema supplies. The shadowing operator raises, so a lookup that resolved to it fails
 * the test.
 */
class SearchPathShadowingCompatIT extends AbstractCompatPostgresIT {

    private static final String SCHEMA = "shadow_compat";

    private static void exec(Connection con, String sql) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute(sql);
        }
    }

    private static int oid(Connection con, String typeName) throws SQLException {
        try (Statement st = con.createStatement();
                ResultSet rs = st.executeQuery("SELECT '" + typeName + "'::regtype::oid::int4")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    @Test
    void catalogLookupsUsePgCatalogOperators() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
            exec(con, "CREATE SCHEMA " + SCHEMA);
            exec(con, "SET search_path = " + SCHEMA + ", public");
            exec(con, "CREATE TYPE sh_mood AS ENUM ('sad', 'ok')");
            exec(con, "CREATE TABLE sh_t (m sh_mood)");
            exec(con, "INSERT INTO sh_t VALUES ('ok')");
            exec(
                    con,
                    "CREATE FUNCTION " + SCHEMA + ".shadow_eq(oid, int4) RETURNS bool LANGUAGE plpgsql"
                            + " AS $$BEGIN RAISE EXCEPTION 'shadowing operator ran'; END$$");
            exec(
                    con,
                    "CREATE OPERATOR " + SCHEMA + ".= (LEFTARG = oid, RIGHTARG = int4, PROCEDURE = " + SCHEMA
                            + ".shadow_eq)");

            assertEquals(
                    "sh_mood", con.unwrap(BaseConnection.class).getTypeInfo().getPGType(oid(con, "sh_mood")));
            try (Statement st = con.createStatement();
                    ResultSet rs = st.executeQuery("SELECT m FROM sh_t")) {
                PGResultSetMetaData md = assertInstanceOf(PGResultSetMetaData.class, rs.getMetaData());
                assertEquals("m", md.getBaseColumnName(1));
                assertTrue(rs.next());
                assertEquals("ok", rs.getObject(1).toString());
            }
        }
    }
}
