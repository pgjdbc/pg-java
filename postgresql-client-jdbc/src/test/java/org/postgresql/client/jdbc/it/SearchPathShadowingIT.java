package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * DatabaseMetaData, ResultSetMetaData and updatable result sets must not run an operator that a
 * search_path schema supplies with an exact signature match pg_catalog lacks. Each shadowing
 * operator raises, so a catalog query that resolved to one fails the test.
 */
class SearchPathShadowingIT extends AbstractJdbcPostgresIT {

    private static final String SCHEMA = "shadow_jdbc";

    /** Left type, right type and operator of each shadowed signature. */
    private static final String[][] SHADOWED = {
        {"name", "varchar", "~~"},
        {"name", "name", "!~~"},
        {"name", "varchar", "="},
        {"oid", "int4", "="},
        {"oid", "regclass", "="},
        {"regproc", "regproc", "<>"},
        {"name", "name", "||"},
    };

    private static void exec(Connection con, String sql) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute(sql);
        }
    }

    private static int drain(ResultSet rs) throws SQLException {
        try (rs) {
            int rows = 0;
            while (rs.next()) {
                rows++;
            }
            return rows;
        }
    }

    private static Connection shadowedConnection() throws SQLException {
        Connection con = connect();
        exec(con, "DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        exec(con, "CREATE SCHEMA " + SCHEMA);
        exec(con, "SET search_path = " + SCHEMA + ", public");
        exec(con, "CREATE TABLE sh_parent (id int4 PRIMARY KEY, label text)");
        exec(con, "CREATE TABLE sh_child (id serial PRIMARY KEY, parent int4 REFERENCES sh_parent)");
        exec(con, "CREATE INDEX sh_child_parent ON sh_child (parent)");
        exec(con, "CREATE TYPE sh_pair AS (a int4, b text)");
        exec(con, "CREATE FUNCTION sh_fn(x int4) RETURNS sh_pair LANGUAGE sql AS $$SELECT $1, 'v'::text$$");
        exec(con, "INSERT INTO sh_parent VALUES (1, 'one')");
        for (int i = 0; i < SHADOWED.length; i++) {
            String[] s = SHADOWED[i];
            String fn = SCHEMA + ".shadow_" + i;
            String returns = "||".equals(s[2]) ? "text" : "bool";
            exec(
                    con,
                    "CREATE FUNCTION " + fn + "(" + s[0] + ", " + s[1] + ") RETURNS " + returns
                            + " LANGUAGE plpgsql AS $$BEGIN RAISE EXCEPTION 'shadowing operator " + s[2]
                            + " ran'; END$$");
            exec(
                    con,
                    "CREATE OPERATOR " + SCHEMA + "." + s[2] + " (LEFTARG = " + s[0] + ", RIGHTARG = " + s[1]
                            + ", PROCEDURE = " + fn + ")");
        }
        return con;
    }

    @Test
    void databaseMetaDataUsesPgCatalogOperators() throws SQLException {
        try (Connection con = shadowedConnection()) {
            DatabaseMetaData md = con.getMetaData();
            assertTrue(drain(md.getTables(null, SCHEMA, "sh_%", null)) >= 2);
            assertTrue(drain(md.getColumns(null, SCHEMA, "sh_parent", "%")) >= 2);
            assertTrue(drain(md.getSchemas(null, SCHEMA)) >= 1);
            assertEquals(1, drain(md.getPrimaryKeys(null, SCHEMA, "sh_parent")));
            assertEquals(1, drain(md.getImportedKeys(null, SCHEMA, "sh_child")));
            assertEquals(1, drain(md.getExportedKeys(null, SCHEMA, "sh_parent")));
            assertEquals(1, drain(md.getCrossReference(null, SCHEMA, "sh_parent", null, SCHEMA, "sh_child")));
            assertTrue(drain(md.getIndexInfo(null, SCHEMA, "sh_child", false, false)) >= 2);
            assertTrue(drain(md.getBestRowIdentifier(null, SCHEMA, "sh_parent", 0, false)) >= 1);
            assertTrue(drain(md.getTypeInfo()) > 0);
            assertTrue(drain(md.getFunctions(null, SCHEMA, "sh_fn")) >= 1);
            assertTrue(drain(md.getFunctionColumns(null, SCHEMA, "sh_fn", "%")) >= 1);
            drain(md.getProcedures(null, SCHEMA, "%"));
            assertTrue(drain(md.getProcedureColumns(null, SCHEMA, "sh_fn", "%")) >= 1);
            drain(md.getColumnPrivileges(null, SCHEMA, "sh_parent", "%"));
            drain(md.getTablePrivileges(null, SCHEMA, "sh_%"));
            assertTrue(drain(md.getUDTs(null, SCHEMA, "sh_%", null)) >= 1);
            assertEquals(2, drain(md.getAttributes(null, SCHEMA, "sh_pair", "%")));
        }
    }

    @Test
    void resultSetMetaDataUsesPgCatalogOperators() throws SQLException {
        try (Connection con = shadowedConnection();
                Statement st = con.createStatement();
                ResultSet rs = st.executeQuery("SELECT id, label FROM sh_parent")) {
            ResultSetMetaData md = rs.getMetaData();
            assertEquals("sh_parent", md.getTableName(1));
            assertEquals(SCHEMA, md.getSchemaName(1));
            md.isAutoIncrement(1);
            md.isNullable(2);
        }
    }

    @Test
    void updatableResultSetUsesPgCatalogOperators() throws SQLException {
        try (Connection con = shadowedConnection();
                Statement st = con.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_UPDATABLE);
                ResultSet rs = st.executeQuery("SELECT id, label FROM sh_parent")) {
            assertTrue(rs.next());
            rs.updateString("label", "uno");
            rs.updateRow();
        }
    }
}
