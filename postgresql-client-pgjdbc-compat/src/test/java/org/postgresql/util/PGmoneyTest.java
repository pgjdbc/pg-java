package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** Covers the pgjdbc-compatible money value type. */
class PGmoneyTest {

    @Test
    void parsesServerTextForms() throws SQLException {
        assertEquals(1234.56, new PGmoney("$1,234.56").val);
        assertEquals(-3.50, new PGmoney("($3.50)").val);
        assertEquals(0.0, new PGmoney("$0.00").val);
    }

    @Test
    void nullValueSetsIsNull() throws SQLException {
        PGmoney money = new PGmoney();
        money.setValue(null);
        assertTrue(money.isNull);
        assertNull(money.getValue());
    }

    @Test
    void rendersPgjdbcTextForm() {
        assertEquals("$12.34", new PGmoney(12.34).getValue());
        assertEquals("-$12.34", new PGmoney(-12.34).getValue());
    }

    @Test
    void equalsComparesAmountAndNullness() throws SQLException {
        assertEquals(new PGmoney(5.0), new PGmoney(5.0));
        assertNotEquals(new PGmoney(5.0), new PGmoney(6.0));
        PGmoney nullMoney = new PGmoney();
        nullMoney.setValue(null);
        PGmoney otherNull = new PGmoney();
        otherNull.setValue(null);
        assertEquals(nullMoney, otherNull);
        assertNotEquals(nullMoney, new PGmoney(0.0));
        assertFalse(new PGmoney(0.0).isNull);
    }

    @Test
    void malformedTextThrows() {
        assertThrows(SQLException.class, () -> new PGmoney("bogus"));
    }
}
