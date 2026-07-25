package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.geometric.PGbox;
import org.postgresql.geometric.PGcircle;
import org.postgresql.geometric.PGline;
import org.postgresql.geometric.PGlseg;
import org.postgresql.geometric.PGpath;
import org.postgresql.geometric.PGpoint;
import org.postgresql.geometric.PGpolygon;
import org.postgresql.util.PGInterval;
import org.postgresql.util.PGmoney;
import org.postgresql.util.PGobject;

/**
 * Pins pgjdbc's PGobject NULL contract (mirrors pgjdbc's PGObjectGetTest/PGObjectSetTest): a SQL NULL
 * read as {@code getObject(col, PGobject-type)} returns a non-null instance of the column type's
 * subclass carrying a null value, while plain {@code getObject(col)} returns Java null; and a PGobject
 * bound with a null value round-trips as that typed null.
 */
class PGobjectNullContractIT extends AbstractCompatPostgresIT {

    private record Case(String typeName, Class<? extends PGobject> subtype) {}

    private static final Case[] CASES = {
        new Case("inet", PGobject.class),
        new Case("box", PGbox.class),
        new Case("circle", PGcircle.class),
        new Case("line", PGline.class),
        new Case("lseg", PGlseg.class),
        new Case("path", PGpath.class),
        new Case("point", PGpoint.class),
        new Case("polygon", PGpolygon.class),
        new Case("money", PGmoney.class),
        new Case("interval", PGInterval.class),
    };

    private static String print(Object o) {
        if (!(o instanceof PGobject pg)) {
            return String.valueOf(o);
        }
        return pg.getClass().getSimpleName() + "(type=" + pg.getType() + ", value=" + pg.getValue() + ")";
    }

    @Test
    void getNullAsPGobjectAndSubtype() throws SQLException {
        try (Connection con = connect()) {
            for (Case c : CASES) {
                String expected = c.subtype().getSimpleName() + "(type=" + c.typeName() + ", value=null)";
                try (PreparedStatement ps = con.prepareStatement("select null::" + c.typeName());
                        ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    // getObject(col, PGobject.class) returns the registered subclass for the column type.
                    assertEquals(expected, print(rs.getObject(1, PGobject.class)), c.typeName() + " as PGobject");
                    // getObject(col, subtype) returns the same.
                    assertEquals(expected, print(rs.getObject(1, c.subtype())), c.typeName() + " as " + c.subtype());
                    // plain getObject(col) on a NULL returns Java null.
                    assertNull(rs.getObject(1), c.typeName() + " as plain getObject");
                }
            }
        }
    }

    @Test
    void setNullPGobjectRoundTrips() throws SQLException {
        try (Connection con = connect()) {
            for (Case c : CASES) {
                String expected = c.subtype().getSimpleName() + "(type=" + c.typeName() + ", value=null)";
                PGobject value = new PGobject();
                value.setType(c.typeName());
                value.setValue(null);
                assertTrue(value.isNull());
                try (PreparedStatement ps = con.prepareStatement("select ?::" + c.typeName())) {
                    ps.setObject(1, value);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals(
                                expected, print(rs.getObject(1, c.subtype())), c.typeName() + " set-null round trip");
                        assertNull(rs.getObject(1), c.typeName() + " set-null plain getObject");
                    }
                }
            }
        }
    }
}
