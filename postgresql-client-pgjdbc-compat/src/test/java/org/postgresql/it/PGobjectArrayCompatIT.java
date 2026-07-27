package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.postgresql.geometric.PGpoint;
import org.postgresql.util.PGobject;

/**
 * Binding an array whose elements are {@code org.postgresql.*} vendor values. Registering the scalar
 * codec is not enough: a {@code List} parameter resolves its array codec by the element's Java
 * class, so without one the bind failed outright rather than degrading to a literal.
 */
class PGobjectArrayCompatIT extends AbstractCompatPostgresIT {

    @Test
    void bindsAnArrayOfGeometricValues() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT ?::point[]")) {
            Array arr = con.createArrayOf("point", new Object[] {new PGpoint(1, 2), new PGpoint(3, 4)});
            ps.setArray(1, arr);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                Object[] out = (Object[]) rs.getArray(1).getArray();
                assertEquals(2, out.length);
                assertEquals(new PGpoint(1, 2), assertInstanceOf(PGpoint.class, out[0]));
                assertEquals(new PGpoint(3, 4), out[1]);
            }
        }
    }

    /**
     * A plain PGobject names its own type, so its array has no OID the driver could know. It binds
     * as a literal under the unspecified OID and the caller's cast decides -- which is how ported
     * code writes it.
     */
    @Test
    void bindsAnArrayOfPlainPGobjectsUnderTheCallersCast() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("DROP TYPE IF EXISTS pgo_arr_t CASCADE");
                stmt.execute("CREATE TYPE pgo_arr_t AS (a int)");
            }
            try {
                PGobject one = new PGobject();
                one.setType("pgo_arr_t");
                one.setValue("(1)");
                PGobject two = new PGobject();
                two.setType("pgo_arr_t");
                two.setValue("(2)");

                try (PreparedStatement ps = con.prepareStatement("SELECT ?::pgo_arr_t[]")) {
                    ps.setArray(1, con.createArrayOf("pgo_arr_t", new Object[] {one, two}));
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        Object[] out = (Object[]) rs.getArray(1).getArray();
                        assertEquals(2, out.length);
                    }
                }
            } finally {
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("DROP TYPE IF EXISTS pgo_arr_t CASCADE");
                }
            }
        }
    }

    /** A type name that needs quoting is the caller's to write; the driver must not mangle the value. */
    @Test
    void bindsAnArrayOfPGobjectsForAQuotedTypeName() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("DROP TYPE IF EXISTS \"Pgo.Evil\" CASCADE");
                stmt.execute("CREATE TYPE \"Pgo.Evil\" AS (a int)");
            }
            try {
                PGobject value = new PGobject();
                value.setType("\"Pgo.Evil\"");
                value.setValue("(7)");
                try (PreparedStatement ps = con.prepareStatement("SELECT ?::\"Pgo.Evil\"[]")) {
                    ps.setArray(1, con.createArrayOf("\"Pgo.Evil\"", new Object[] {value}));
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals(1, ((Object[]) rs.getArray(1).getArray()).length);
                    }
                }
            } finally {
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("DROP TYPE IF EXISTS \"Pgo.Evil\" CASCADE");
                }
            }
        }
    }
}
