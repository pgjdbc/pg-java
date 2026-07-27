package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code getArray} for an array whose element type the driver has no codec for. The value arrives as
 * its literal, and reporting "not an array" for something the caller can see is an array is the
 * wrong answer -- the elements come back as text, because there is nothing to decode them with.
 */
class ArrayWithoutCodecIT extends AbstractJdbcPostgresIT {

    @Test
    void aCompositeArrayReadsItsElementsAsText() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            stmt.execute("DROP TYPE IF EXISTS awc_pair CASCADE");
            stmt.execute("CREATE TYPE awc_pair AS (a int, b text)");
            try (ResultSet rs = stmt.executeQuery("SELECT ARRAY[ROW(1,'x')::awc_pair, ROW(2,'y')::awc_pair]")) {
                assertTrue(rs.next());
                Object[] elements = (Object[]) rs.getArray(1).getArray();
                assertEquals(2, elements.length);
                assertEquals("(1,x)", elements[0]);
                assertEquals("(2,y)", elements[1]);
            } finally {
                stmt.execute("DROP TYPE IF EXISTS awc_pair CASCADE");
            }
        }
    }

    /**
     * box separates array elements with a semicolon, not a comma. Assuming a comma would split each
     * box in half, so the delimiter comes from the catalog.
     */
    @Test
    void aBoxArrayUsesItsOwnDelimiter() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT '{(1,2),(3,4);(5,6),(7,8)}'::box[]")) {
            assertTrue(rs.next());
            Object[] elements = (Object[]) rs.getArray(1).getArray();
            assertEquals(
                    2, elements.length, () -> "split on the wrong delimiter: " + java.util.Arrays.toString(elements));
            assertEquals("(3,4),(1,2)", elements[0]);
            assertEquals("(7,8),(5,6)", elements[1]);
        }
    }

    /** A column that genuinely is not an array still says so. */
    @Test
    void aScalarColumnIsStillNotAnArray() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT 'plain'::text")) {
            assertTrue(rs.next());
            assertThrows(SQLException.class, () -> rs.getArray(1));
        }
    }
}
