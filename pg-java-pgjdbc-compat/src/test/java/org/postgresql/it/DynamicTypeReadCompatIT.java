package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PGobject;

/**
 * Pins pgjdbc's read shape for types whose OIDs are assigned per database (mirrors pgjdbc's
 * CompositeTest core expectations): untyped {@code getObject} on a user-defined composite or enum
 * column returns a {@link PGobject} whose type is the real catalog name and whose value is the text
 * form, and result-set metadata reports that name -- resolved lazily through one {@code pg_type}
 * lookup per distinct OID per connection.
 */
class DynamicTypeReadCompatIT extends AbstractCompatPostgresIT {

    @Test
    void compositeReadsAsPGobjectWithResolvedTypeName() throws SQLException {
        try (Connection con = connect()) {
            try (Statement st = con.createStatement()) {
                st.execute("DROP TYPE IF EXISTS dtr_simple");
                st.execute("CREATE TYPE dtr_simple AS (i int, d numeric, t text)");
            }
            try (PreparedStatement ps = con.prepareStatement("SELECT '(1,2.2,)'::dtr_simple");
                    ResultSet rs = ps.executeQuery()) {
                assertEquals("dtr_simple", rs.getMetaData().getColumnTypeName(1));
                assertTrue(rs.next());
                PGobject pgo = assertInstanceOf(PGobject.class, rs.getObject(1));
                assertEquals("dtr_simple", pgo.getType());
                assertEquals("(1,2.2,)", pgo.getValue());
            } finally {
                try (Statement st = con.createStatement()) {
                    st.execute("DROP TYPE IF EXISTS dtr_simple");
                }
            }
        }
    }

    @Test
    void enumReadsAsPGobjectWithResolvedTypeName() throws SQLException {
        try (Connection con = connect()) {
            try (Statement st = con.createStatement()) {
                st.execute("DROP TYPE IF EXISTS dtr_mood");
                st.execute("CREATE TYPE dtr_mood AS ENUM ('sad', 'ok', 'happy')");
            }
            try (PreparedStatement ps = con.prepareStatement("SELECT 'happy'::dtr_mood");
                    ResultSet rs = ps.executeQuery()) {
                assertEquals("dtr_mood", rs.getMetaData().getColumnTypeName(1));
                assertTrue(rs.next());
                PGobject pgo = assertInstanceOf(PGobject.class, rs.getObject(1));
                assertEquals("dtr_mood", pgo.getType());
                assertEquals("happy", pgo.getValue());
            } finally {
                try (Statement st = con.createStatement()) {
                    st.execute("DROP TYPE IF EXISTS dtr_mood");
                }
            }
        }
    }

    @Test
    void ordinaryTextColumnsStayStrings() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT 'plain'::text, 42::int4");
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertEquals("plain", rs.getObject(1));
            assertEquals(42, rs.getObject(2));
        }
    }
}
