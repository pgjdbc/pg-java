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
 * Pins pgjdbc's bit/varbit read shape through the compat surface (mirrors pgjdbc's BitFieldTest):
 * untyped {@code getObject} on a single-bit {@code bit} column returns {@link Boolean}; a wider
 * {@code bit(n)} and every {@code varbit} return a {@link PGobject} carrying the 0/1 text; and
 * {@code getString} always returns the bit string. Also covers binding a {@code PGobject} typed
 * bit/varbit as a parameter.
 */
class BitFieldCompatIT extends AbstractCompatPostgresIT {

    private static final String WIDE_BITS = "0101010100101010101010100101";

    private record Case(String columnType, String bitValue, boolean expectBoolean, String pgObjectType) {}

    private static final Case[] CASES = {
        new Case("bit", "0", true, "bit"),
        new Case("bit", "1", true, "bit"),
        new Case("bit(1)", "1", true, "bit"),
        new Case("bit(" + WIDE_BITS.length() + ")", WIDE_BITS, false, "bit"),
        new Case("varbit(1)", "1", false, "varbit"),
        new Case("varbit(" + WIDE_BITS.length() + ")", WIDE_BITS, false, "varbit"),
    };

    @Test
    void getObjectShapesAndSetBitParameter() throws SQLException {
        try (Connection con = connect()) {
            int i = 0;
            for (Case c : CASES) {
                String table = "test_bit_field_" + i++;
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("CREATE TEMP TABLE " + table + " (field_bit " + c.columnType() + ")");
                    stmt.execute("INSERT INTO " + table + " VALUES (b'" + c.bitValue() + "')");
                }
                // Untyped getObject read shape.
                try (PreparedStatement ps = con.prepareStatement("SELECT field_bit FROM " + table)) {
                    checkValue(ps, c);
                }
                // A PGobject typed bit/varbit binds as that type and matches in a predicate.
                try (PreparedStatement ps =
                        con.prepareStatement("SELECT field_bit FROM " + table + " WHERE field_bit = ?")) {
                    PGobject param = new PGobject();
                    param.setType(c.pgObjectType());
                    param.setValue(c.bitValue());
                    ps.setObject(1, param);
                    checkValue(ps, c);
                }
            }
        }
    }

    private static void checkValue(PreparedStatement ps, Case c) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), c.toString());
            Object o = rs.getObject(1);
            if (c.expectBoolean()) {
                Boolean b = assertInstanceOf(Boolean.class, o, c.toString());
                assertEquals(c.bitValue().charAt(0) == '1', b, c.toString());
            } else {
                PGobject pgObject = assertInstanceOf(PGobject.class, o, c.toString());
                assertEquals(c.pgObjectType(), pgObject.getType(), c.toString());
                assertEquals(c.bitValue(), pgObject.getValue(), c.toString());
            }
            assertEquals(c.bitValue(), rs.getString(1), c.toString());
        }
    }
}
