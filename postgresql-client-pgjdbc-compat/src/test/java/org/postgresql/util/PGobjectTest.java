package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** Connection-free contract tests for the pgjdbc-compatible {@link PGobject} value carrier (N4.3). */
class PGobjectTest {

    @Test
    void typeAndValueRoundTrip() throws SQLException {
        PGobject p = new PGobject();
        p.setType("json");
        p.setValue("{\"a\":1}");
        assertEquals("json", p.getType());
        assertEquals("{\"a\":1}", p.getValue());
    }

    @Test
    void toStringReturnsValue() throws SQLException {
        PGobject p = new PGobject();
        p.setValue("{\"a\":1}");
        assertEquals("{\"a\":1}", p.toString());
    }

    @Test
    void freshObjectIsNull() {
        PGobject p = new PGobject();
        assertTrue(p.isNull());
        assertNull(p.getValue());
    }

    @Test
    void equalsAndHashCodeByValue() throws SQLException {
        PGobject a = new PGobject();
        a.setType("json");
        a.setValue("{}");
        PGobject b = new PGobject();
        b.setType("jsonb"); // different type, same value: pgjdbc compares value only
        b.setValue("{}");
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());

        b.setValue("{\"x\":1}");
        assertNotEquals(a, b);
    }

    @Test
    void cloneIsIndependentCopy() throws SQLException, CloneNotSupportedException {
        PGobject p = new PGobject();
        p.setType("point");
        p.setValue("(1,2)");
        PGobject c = (PGobject) p.clone();
        assertEquals(p, c);
        assertEquals("point", c.getType());
        c.setValue("(3,4)");
        assertNotEquals(p, c);
    }
}
