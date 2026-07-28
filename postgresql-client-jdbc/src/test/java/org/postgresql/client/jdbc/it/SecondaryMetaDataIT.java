package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The secondary DatabaseMetaData methods (N3.11): {@code getVersionColumns} and
 * {@code getAttributes} answer from the catalog, and the three that stay empty do so because
 * PostgreSQL has nothing to put in them, not because the query is missing.
 */
class SecondaryMetaDataIT extends AbstractJdbcPostgresIT {

    private static void exec(Connection con, String sql) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute(sql);
        }
    }

    /** ctid is the one system column an UPDATE is guaranteed to move, so it is the version column. */
    @Test
    void versionColumnsReportsCtid() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP TABLE IF EXISTS smd_versioned");
            exec(con, "CREATE TABLE smd_versioned(id int primary key, label text)");
            try (ResultSet rs = con.getMetaData().getVersionColumns(null, null, "smd_versioned")) {
                assertTrue(rs.next());
                assertEquals("ctid", rs.getString("COLUMN_NAME"));
                assertEquals("tid", rs.getString("TYPE_NAME"));
                assertEquals(Types.OTHER, rs.getInt("DATA_TYPE"));
                assertEquals(DatabaseMetaData.versionColumnPseudo, rs.getShort("PSEUDO_COLUMN"));
                assertNull(rs.getObject("SCOPE"));
                assertFalse(rs.next());
            }
            exec(con, "DROP TABLE smd_versioned");
        }
    }

    /** A catalog that names another database selects nothing, since only the connected one is visible. */
    @Test
    void versionColumnsIsEmptyForAnotherCatalog() throws SQLException {
        try (Connection con = connect()) {
            try (ResultSet rs = con.getMetaData().getVersionColumns("no_such_database", null, "anything")) {
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void attributesDescribeACompositeType() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP TYPE IF EXISTS smd_point CASCADE");
            exec(con, "CREATE TYPE smd_point AS (x numeric(8,3), label varchar(16))");
            List<String> names = new ArrayList<>();
            try (ResultSet rs = con.getMetaData().getAttributes(null, "public", "smd_point", "%")) {
                assertTrue(rs.next());
                names.add(rs.getString("ATTR_NAME"));
                assertEquals("smd_point", rs.getString("TYPE_NAME"));
                assertEquals(Types.NUMERIC, rs.getInt("DATA_TYPE"));
                assertEquals("numeric", rs.getString("ATTR_TYPE_NAME"));
                assertEquals(8, rs.getInt("ATTR_SIZE"));
                assertEquals(3, rs.getInt("DECIMAL_DIGITS"));
                assertEquals(1, rs.getInt("ORDINAL_POSITION"));
                assertEquals("YES", rs.getString("IS_NULLABLE"));

                assertTrue(rs.next());
                names.add(rs.getString("ATTR_NAME"));
                assertEquals(Types.VARCHAR, rs.getInt("DATA_TYPE"));
                assertEquals(16, rs.getInt("ATTR_SIZE"));
                assertEquals(16, rs.getInt("CHAR_OCTET_LENGTH"));
                assertEquals(2, rs.getInt("ORDINAL_POSITION"));
                assertFalse(rs.next());
            }
            assertEquals(List.of("x", "label"), names);
            exec(con, "DROP TYPE smd_point");
        }
    }

    /** The attribute-name filter narrows the rows without renumbering ORDINAL_POSITION. */
    @Test
    void attributeNameFilterKeepsTheRealOrdinal() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP TYPE IF EXISTS smd_triple CASCADE");
            exec(con, "CREATE TYPE smd_triple AS (a int, b int, c int)");
            try (ResultSet rs = con.getMetaData().getAttributes(null, "public", "smd_triple", "c")) {
                assertTrue(rs.next());
                assertEquals("c", rs.getString("ATTR_NAME"));
                assertEquals(3, rs.getInt("ORDINAL_POSITION"), "the filter must not renumber the attribute");
                assertFalse(rs.next());
            }
            exec(con, "DROP TYPE smd_triple");
        }
    }

    /** A table's implicit rowtype is not a standalone composite type, so it is not an attribute source. */
    @Test
    void attributesIgnoresATablesRowtype() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP TABLE IF EXISTS smd_plain");
            exec(con, "CREATE TABLE smd_plain(id int)");
            try (ResultSet rs = con.getMetaData().getAttributes(null, "public", "smd_plain", "%")) {
                assertFalse(rs.next());
            }
            exec(con, "DROP TABLE smd_plain");
        }
    }

    /**
     * The three that stay empty answer with the right shape rather than throwing, so a caller
     * surveying the metadata surface keeps working.
     */
    @Test
    void theDeliberatelyEmptyOnesAreStillShaped() throws SQLException {
        try (Connection con = connect()) {
            DatabaseMetaData md = con.getMetaData();
            try (ResultSet rs = md.getSuperTypes(null, "%", "%")) {
                assertFalse(rs.next());
                assertEquals(6, rs.getMetaData().getColumnCount());
                assertEquals("TYPE_CAT", rs.getMetaData().getColumnLabel(1));
            }
            try (ResultSet rs = md.getSuperTables(null, "%", "%")) {
                assertFalse(rs.next());
                assertEquals(4, rs.getMetaData().getColumnCount());
                assertEquals("SUPERTABLE_NAME", rs.getMetaData().getColumnLabel(4));
            }
            try (ResultSet rs = md.getPseudoColumns(null, "%", "%", "%")) {
                assertFalse(rs.next());
                assertEquals("TABLE_CAT", rs.getMetaData().getColumnLabel(1));
            }
        }
    }
}
