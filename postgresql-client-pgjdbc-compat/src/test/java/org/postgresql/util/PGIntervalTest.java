package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgInterval;

/** Connection-free contract tests for the pgjdbc-compatible {@link PGInterval} (N4.3). */
class PGIntervalTest {

    @Test
    void componentsConstructor() {
        PGInterval iv = new PGInterval(1, 2, 3, 4, 5, 6.0);
        assertEquals("interval", iv.getType());
        assertEquals(1, iv.getYears());
        assertEquals(2, iv.getMonths());
        assertEquals(3, iv.getDays());
        assertEquals(4, iv.getHours());
        assertEquals(5, iv.getMinutes());
        assertEquals(6.0, iv.getSeconds());
    }

    @Test
    void parsesIso8601AsTheDriverEmits() throws SQLException {
        PGInterval iv = new PGInterval("P1Y2M3DT4H5M6S");
        assertEquals(new PGInterval(1, 2, 3, 4, 5, 6.0), iv);
    }

    @Test
    void parsesIso8601FractionalAndNegative() throws SQLException {
        PGInterval iv = new PGInterval("P0Y0M0DT0H0M-1.5S");
        assertEquals(-1.5, iv.getSeconds());
    }

    @Test
    void parsesTraditionalTokenForm() throws SQLException {
        PGInterval iv = new PGInterval("1 years 2 mons 3 days 4 hours 5 mins 6 secs");
        assertEquals(new PGInterval(1, 2, 3, 4, 5, 6.0), iv);
    }

    @Test
    void parsesTraditionalWithClockAndAgo() throws SQLException {
        PGInterval iv = new PGInterval("@ 1 year 2 mons 3 days 04:05:06 ago");
        assertEquals(new PGInterval(-1, -2, -3, -4, -5, -6.0), iv);
    }

    @Test
    void getValueRoundTripsThroughSetValue() throws SQLException {
        PGInterval iv = new PGInterval(1, 2, 3, 4, 5, 6.5);
        PGInterval reparsed = new PGInterval(iv.getValue());
        assertEquals(iv, reparsed);
    }

    @Test
    void bridgesCorePgInterval() {
        PgInterval core = new PgInterval(1, 2, 3, 4, 5, 6, 500_000);
        PGInterval iv = PGInterval.from(core);
        assertEquals(6.5, iv.getSeconds());
        PgInterval back = iv.toPgInterval();
        assertEquals(core, back);
    }

    @Test
    void wholeAndMicroSecondsSplit() {
        PGInterval iv = new PGInterval(0, 0, 0, 0, 0, 6.5);
        assertEquals(6, iv.getWholeSeconds());
        assertEquals(500_000, iv.getMicroSeconds());
    }

    @Test
    void rejectsUnknownUnit() {
        assertThrows(SQLException.class, () -> new PGInterval("3 fortnights"));
    }

    @Test
    void malformedTextIsAnSqlException() {
        for (String text : new String[] {"P1xY", "Pabc", "1 years 2 mon x days", "x years", "@ 1 days ago 2"}) {
            assertThrows(SQLException.class, () -> new PGInterval().setValue(text), text);
        }
    }
}
