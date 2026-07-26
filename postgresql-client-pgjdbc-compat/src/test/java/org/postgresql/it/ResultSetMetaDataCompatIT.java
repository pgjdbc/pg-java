package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.postgresql.PGResultSetMetaData;
import org.postgresql.core.Field;

/**
 * The {@link PGResultSetMetaData} vendor extensions (mirrors what pgjdbc's {@code
 * ResultSetMetaDataTest} asks of them): the base column/table/schema names answer the source a
 * column refers to, independently of how the query aliased it, and are empty for a column that has
 * no source. {@code getFormat} reports the wire format the values actually arrived in.
 */
class ResultSetMetaDataCompatIT extends AbstractCompatPostgresIT {

    @Test
    void baseNamesAnswerTheSourceColumnNotTheAlias() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE TEMP TABLE rsmd_base (a int, b text)");
            }
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT a AS aliased, b, a + 1 AS computed FROM rsmd_base")) {
                PGResultSetMetaData md = assertInstanceOf(PGResultSetMetaData.class, rs.getMetaData());

                // The alias is what JDBC reports; the base name is what the column really is.
                assertEquals("aliased", rs.getMetaData().getColumnLabel(1));
                assertEquals("a", md.getBaseColumnName(1));
                assertEquals("b", md.getBaseColumnName(2));
                assertEquals("rsmd_base", md.getBaseTableName(1));

                // An expression refers to no column, so every base name is absent rather than guessed.
                assertEquals("", md.getBaseColumnName(3));
                assertEquals("", md.getBaseTableName(3));
                assertEquals("", md.getBaseSchemaName(3));
            }
        }
    }

    /**
     * pgjdbc's getSchemaName is unconditionally "" -- it never resolved one -- so the compat layer
     * reports the same and keeps the resolved schema on getBaseSchemaName. The native driver answers
     * getSchemaName properly; this is a divergence the compat layer creates on purpose.
     */
    @Test
    void jdbcSchemaNameIsEmptyButTheBaseSchemaNameIsReal() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE TABLE IF NOT EXISTS rsmd_schema (a int)");
            }
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT a, a + 1 FROM rsmd_schema")) {
                ResultSetMetaData md = rs.getMetaData();
                PGResultSetMetaData pg = assertInstanceOf(PGResultSetMetaData.class, md);

                assertEquals("", md.getSchemaName(1));
                assertEquals("public", pg.getBaseSchemaName(1));

                // An expression has no source, so even the base name is absent.
                assertEquals("", md.getSchemaName(2));
                assertEquals("", pg.getBaseSchemaName(2));

                // The table name is not subject to the same fiction: pgjdbc reports it too.
                assertEquals("rsmd_schema", md.getTableName(1));
            } finally {
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("DROP TABLE IF EXISTS rsmd_schema");
                }
            }
        }
    }

    /**
     * A rename is visible to the next statement. pgjdbc caches base names for the life of the
     * connection and keeps reporting the old one; we resolve per metadata instance, so this is a
     * deliberate difference rather than an accident, and worth pinning as such.
     */
    @Test
    void baseColumnNameFollowsARename() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE TEMP TABLE rsmd_rename (a int)");
            }
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT a FROM rsmd_rename")) {
                assertEquals("a", ((PGResultSetMetaData) rs.getMetaData()).getBaseColumnName(1));
            }
            try (Statement stmt = con.createStatement()) {
                stmt.execute("ALTER TABLE rsmd_rename RENAME COLUMN a TO b");
            }
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT b FROM rsmd_rename")) {
                assertEquals("b", ((PGResultSetMetaData) rs.getMetaData()).getBaseColumnName(1));
            }
        }
    }

    @Test
    void formatReportsTheWireFormatTheValuesArrivedIn() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT 1")) {
            // The simple-query protocol has no binary option, so a plain Statement is always text.
            assertEquals(Field.TEXT_FORMAT, ((PGResultSetMetaData) rs.getMetaData()).getFormat(1));
        }
    }

    /** A prepared statement's describe-only metadata never passes through a ResultSet. */
    @Test
    void preparedStatementMetaDataCarriesTheVendorExtensions() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE TEMP TABLE rsmd_described (a int)");
            }
            try (PreparedStatement ps = con.prepareStatement("SELECT a AS aliased FROM rsmd_described")) {
                ResultSetMetaData md = ps.getMetaData();
                assertEquals(
                        "a", assertInstanceOf(PGResultSetMetaData.class, md).getBaseColumnName(1));
            }
        }
    }
}
