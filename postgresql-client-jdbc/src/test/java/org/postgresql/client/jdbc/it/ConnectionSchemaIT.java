package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code Connection.setSchema}/{@code getSchema}: pointing the session at one schema, and putting it
 * back. Schema names are identifiers, so the ones that need quoting are the interesting cases --
 * an unquoted search_path element silently lower-cases and splits on spaces.
 */
class ConnectionSchemaIT extends AbstractJdbcPostgresIT {

    /** The schema name as SQL, quoted the way the driver has to quote it for search_path. */
    private static String quoted(String name) {
        return '"' + name.replace("\"", "\"\"") + '"';
    }

    private static void withSchemas(Connection con, String... names) throws SQLException {
        try (Statement stmt = con.createStatement()) {
            for (String name : names) {
                stmt.execute("DROP SCHEMA IF EXISTS " + quoted(name) + " CASCADE");
                stmt.execute("CREATE SCHEMA " + quoted(name));
            }
        }
    }

    private static void dropSchemas(Connection con, String... names) throws SQLException {
        try (Statement stmt = con.createStatement()) {
            for (String name : names) {
                stmt.execute("DROP SCHEMA IF EXISTS " + quoted(name) + " CASCADE");
            }
        }
    }

    @Test
    void setSchemaPointsTheSessionAtIt() throws SQLException {
        try (Connection con = connect()) {
            withSchemas(con, "cs_plain");
            try {
                con.setSchema("cs_plain");
                assertEquals("cs_plain", con.getSchema());
            } finally {
                con.setSchema(null);
                dropSchemas(con, "cs_plain");
            }
        }
    }

    /** A name with a space is a legal identifier and must survive as one element, not two. */
    @Test
    void aSchemaNameWithASpaceIsQuoted() throws SQLException {
        try (Connection con = connect()) {
            withSchemas(con, "cs schema 3");
            try {
                con.setSchema("cs schema 3");
                assertEquals("cs schema 3", con.getSchema());
            } finally {
                con.setSchema(null);
                dropSchemas(con, "cs schema 3");
            }
        }
    }

    /** An unquoted search_path element folds to lower case, which would miss this schema entirely. */
    @Test
    void aMixedCaseSchemaNameKeepsItsCase() throws SQLException {
        try (Connection con = connect()) {
            withSchemas(con, "CsMixedCase");
            try {
                con.setSchema("CsMixedCase");
                assertEquals("CsMixedCase", con.getSchema());
            } finally {
                con.setSchema(null);
                dropSchemas(con, "CsMixedCase");
            }
        }
    }

    @Test
    void aNameWithAQuoteIsEscaped() throws SQLException {
        try (Connection con = connect()) {
            withSchemas(con, "cs\"quoted");
            try {
                con.setSchema("cs\"quoted");
                assertEquals("cs\"quoted", con.getSchema());
            } finally {
                con.setSchema(null);
                dropSchemas(con, "cs\"quoted");
            }
        }
    }

    /**
     * null resets the search path to its defaults. It used to throw NullPointerException, wrapped
     * into a message-less SQLException -- which every test in pgjdbc's SchemaTest hit in teardown.
     */
    @Test
    void setSchemaNullResetsToTheDefault() throws SQLException {
        try (Connection con = connect()) {
            withSchemas(con, "cs_reset");
            try {
                String original = con.getSchema();
                con.setSchema("cs_reset");
                assertEquals("cs_reset", con.getSchema());
                assertNotEquals(original, con.getSchema());

                con.setSchema(null);
                assertEquals(original, con.getSchema());

                // The reset reached the server, not just the driver's own tracking.
                try (Statement stmt = con.createStatement();
                        ResultSet rs = stmt.executeQuery("SHOW search_path")) {
                    assertTrue(rs.next());
                    assertTrue(rs.getString(1).contains("public"), () -> "search_path is " + firstColumn(rs));
                }
            } finally {
                dropSchemas(con, "cs_reset");
            }
        }
    }

    /** The current row's first column, for an assertion message that can afford to fail softly. */
    private static String firstColumn(ResultSet rs) {
        try {
            return rs.getString(1);
        } catch (SQLException e) {
            return "?";
        }
    }
}
