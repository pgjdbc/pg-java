package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Calendar;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.protocol.Oids;

/**
 * The JDBC temporal getters convert the core's natural java.time value (decoded once via getObject)
 * into java.sql.Date/Time/Timestamp. This locks in the observable results across the decode-once
 * refactor (misc-improvements Finding 4): the text form is now a lazy fallback, so these must be
 * unchanged for real temporal columns and NULLs.
 */
class PgResultSetTemporalTest {

    private static PgResultSet resultSet(int typeOid, Object value) {
        RowMetadata metadata = singleColumn(typeOid);
        MaterializedResultStream stream =
                new MaterializedResultStream(metadata, List.<Object[]>of(new Object[] {value}));
        return new PgResultSet(null, stream, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    @Test
    void getDateFromLocalDate() throws SQLException {
        LocalDate date = LocalDate.of(2026, 7, 2);
        PgResultSet rs = resultSet(Oids.DATE, date);
        assertTrue(rs.next());
        assertEquals(Date.valueOf(date), rs.getDate(1));
    }

    @Test
    void getTimeFromLocalTime() throws SQLException {
        LocalTime time = LocalTime.of(13, 45, 30);
        PgResultSet rs = resultSet(Oids.TIME, time);
        assertTrue(rs.next());
        assertEquals(Time.valueOf(time), rs.getTime(1));
    }

    @Test
    void getTimestampFromLocalDateTime() throws SQLException {
        LocalDateTime ts = LocalDateTime.of(2026, 7, 2, 13, 45, 30);
        PgResultSet rs = resultSet(Oids.TIMESTAMP, ts);
        assertTrue(rs.next());
        assertEquals(Timestamp.valueOf(ts), rs.getTimestamp(1));
    }

    @Test
    void getTimestampFromOffsetDateTimeUsesInstant() throws SQLException {
        OffsetDateTime odt = OffsetDateTime.of(2026, 7, 2, 13, 45, 30, 0, ZoneOffset.ofHours(2));
        PgResultSet rs = resultSet(Oids.TIMESTAMPTZ, odt);
        assertTrue(rs.next());
        assertEquals(Timestamp.from(odt.toInstant()), rs.getTimestamp(1));
    }

    @Test
    void getDateFromLocalDateTimeTakesDatePart() throws SQLException {
        LocalDateTime ts = LocalDateTime.of(2026, 7, 2, 13, 45, 30);
        PgResultSet rs = resultSet(Oids.TIMESTAMP, ts);
        assertTrue(rs.next());
        assertEquals(Date.valueOf(ts.toLocalDate()), rs.getDate(1));
    }

    @Test
    void temporalGettersFallBackToTextWhenTheValueIsNotJavaTime() throws SQLException {
        // Task 17: the (Row, col) readers reach row.getString(col) directly in the switch default,
        // so a non-java.time natural value (here a String) still parses via the text fallback.
        PgResultSet date = resultSet(Oids.DATE, "2021-03-14");
        assertTrue(date.next());
        assertEquals(Date.valueOf(LocalDate.of(2021, 3, 14)), date.getDate(1));

        PgResultSet time = resultSet(Oids.TIME, "13:45:30");
        assertTrue(time.next());
        assertEquals(Time.valueOf(LocalTime.of(13, 45, 30)), time.getTime(1));

        PgResultSet ts = resultSet(Oids.TIMESTAMP, "2026-07-02 13:45:30");
        assertTrue(ts.next());
        assertEquals(Timestamp.valueOf(LocalDateTime.of(2026, 7, 2, 13, 45, 30)), ts.getTimestamp(1));
    }

    @Test
    void getObjectReturnsJavaSqlTypesForTemporalColumns() throws SQLException {
        // JDBC Appendix B / pgjdbc: getObject on a temporal column returns java.sql.Date/Time/Timestamp,
        // not the java.time value the codec decodes natively (analysis-013 F6).
        LocalDate date = LocalDate.of(2026, 7, 2);
        assertEquals(Date.valueOf(date), getObjectOf(Oids.DATE, date));
        assertEquals(Date.class, getObjectOf(Oids.DATE, date).getClass());

        LocalTime time = LocalTime.of(13, 45, 30);
        assertEquals(Time.valueOf(time), getObjectOf(Oids.TIME, time));
        assertEquals(
                Time.class,
                getObjectOf(Oids.TIMETZ, time.atOffset(ZoneOffset.ofHours(2))).getClass());

        LocalDateTime ts = LocalDateTime.of(2026, 7, 2, 13, 45, 30);
        assertEquals(Timestamp.valueOf(ts), getObjectOf(Oids.TIMESTAMP, ts));
        OffsetDateTime odt = OffsetDateTime.of(ts, ZoneOffset.ofHours(2));
        assertEquals(Timestamp.from(odt.toInstant()), getObjectOf(Oids.TIMESTAMPTZ, odt));
        assertEquals(Timestamp.class, getObjectOf(Oids.TIMESTAMPTZ, odt).getClass());
    }

    private static Object getObjectOf(int typeOid, Object value) throws SQLException {
        PgResultSet rs = resultSet(typeOid, value);
        assertTrue(rs.next());
        return rs.getObject(1);
    }

    @Test
    void getObjectWithJavaTimeClassMapsByColumnType() throws SQLException {
        // pgjdbc GetObject310Test: each temporal column yields its natural java.time type; a
        // timestamp also yields its LocalDate part, and a timestamptz its OffsetDateTime as UTC.
        LocalDate date = LocalDate.of(2026, 7, 2);
        assertEquals(date, getObjectClass(Oids.DATE, date, LocalDate.class));

        LocalTime time = LocalTime.of(4, 5, 6, 123_456_000);
        assertEquals(time, getObjectClass(Oids.TIME, time, LocalTime.class));

        java.time.OffsetTime otime = time.atOffset(ZoneOffset.ofHours(-8));
        assertEquals(otime, getObjectClass(Oids.TIMETZ, otime, java.time.OffsetTime.class));

        LocalDateTime ldt = LocalDateTime.of(2026, 7, 2, 4, 5, 6, 123_456_000);
        assertEquals(ldt, getObjectClass(Oids.TIMESTAMP, ldt, LocalDateTime.class));
        assertEquals(ldt.toLocalDate(), getObjectClass(Oids.TIMESTAMP, ldt, LocalDate.class));

        OffsetDateTime odt = OffsetDateTime.of(ldt, ZoneOffset.ofHours(2));
        assertEquals(
                odt.withOffsetSameInstant(ZoneOffset.UTC), getObjectClass(Oids.TIMESTAMPTZ, odt, OffsetDateTime.class));
    }

    @Test
    void getObjectWithMismatchedJavaTimeClassThrows42821() {
        // The cross-category asks pgjdbc rejects with DATA_TYPE_MISMATCH (SQLSTATE 42821).
        LocalTime time = LocalTime.of(4, 5, 6);
        assertMismatch(Oids.TIME, time, java.time.OffsetTime.class);
        assertMismatch(Oids.TIME, time, OffsetDateTime.class);
        assertMismatch(Oids.TIME, time, LocalDate.class);
        assertMismatch(Oids.TIME, time, LocalDateTime.class);

        assertMismatch(Oids.TIMETZ, time.atOffset(ZoneOffset.ofHours(-8)), LocalTime.class);
        assertMismatch(Oids.TIMETZ, time.atOffset(ZoneOffset.ofHours(-8)), LocalDateTime.class);

        LocalDateTime ldt = LocalDateTime.of(2026, 7, 2, 4, 5, 6);
        assertMismatch(Oids.TIMESTAMP, ldt, java.time.OffsetTime.class);

        OffsetDateTime odt = OffsetDateTime.of(ldt, ZoneOffset.UTC);
        assertMismatch(Oids.TIMESTAMPTZ, odt, LocalTime.class);
        assertMismatch(Oids.TIMESTAMPTZ, odt, LocalDateTime.class);
    }

    @Test
    void getObjectWithJavaTimeClassOnNullReturnsNull() throws SQLException {
        PgResultSet rs = resultSet(Oids.TIMESTAMP, null);
        assertTrue(rs.next());
        assertNull(rs.getObject(1, LocalDateTime.class));
        assertTrue(rs.wasNull());
    }

    private static <T> T getObjectClass(int typeOid, Object value, Class<T> type) throws SQLException {
        PgResultSet rs = resultSet(typeOid, value);
        assertTrue(rs.next());
        return rs.getObject(1, type);
    }

    private static void assertMismatch(int typeOid, Object value, Class<?> type) {
        SQLException e = org.junit.jupiter.api.Assertions.assertThrows(
                SQLException.class, () -> getObjectClass(typeOid, value, type));
        assertEquals("42821", e.getSQLState(), type.getSimpleName());
    }

    @Test
    void nullTemporalReturnsNullAndSetsWasNull() throws SQLException {
        PgResultSet rs = resultSet(Oids.TIMESTAMP, null);
        assertTrue(rs.next());
        assertNull(rs.getTimestamp(1));
        assertTrue(rs.wasNull());
        assertNull(rs.getDate(1));
        assertNull(rs.getTime(1));
    }

    @Test
    void nullCalendarMatchesPlainGetter() throws SQLException {
        LocalDateTime ts = LocalDateTime.of(2026, 7, 2, 13, 45, 30);
        PgResultSet rs = resultSet(Oids.TIMESTAMP, ts);
        assertTrue(rs.next());
        // A null calendar falls back to the JVM default zone, matching the no-arg getter.
        assertEquals(rs.getTimestamp(1), rs.getTimestamp(1, null));
    }

    @Test
    void getTimestampWithCalendarInterpretsWallClockInTheCalendarZone() throws SQLException {
        // A timestamp WITHOUT time zone is a wall clock: the same value read in two zones is two
        // different instants, offset by the zone difference (A12-M14).
        LocalDateTime wall = LocalDateTime.of(2026, 7, 2, 12, 0, 0);
        Timestamp inUtc = withTimestampCalendar(wall, "UTC");
        Timestamp inPlus2 = withTimestampCalendar(wall, "GMT+2");
        // Noon read as GMT+2 is an earlier instant than noon read as UTC, by exactly two hours.
        assertEquals(2 * 3_600_000L, inUtc.getTime() - inPlus2.getTime());
    }

    @Test
    void getTimestampWithCalendarIgnoresZoneForTimestamptz() throws SQLException {
        // A timestamptz is an absolute instant; the calendar zone must not shift it.
        OffsetDateTime odt = OffsetDateTime.of(2026, 7, 2, 12, 0, 0, 0, ZoneOffset.UTC);
        Timestamp inUtc = resultSetGetTs(Oids.TIMESTAMPTZ, odt, "UTC");
        Timestamp inPlus5 = resultSetGetTs(Oids.TIMESTAMPTZ, odt, "GMT+5");
        assertEquals(inUtc, inPlus5);
        assertEquals(Timestamp.from(odt.toInstant()), inUtc);
    }

    @Test
    void labelGettersHonorTheCalendarZone() throws SQLException {
        // Regression (cleanup-001): getDate/getTime/getTimestamp(String, Calendar) used to drop the
        // calendar and delegate to the no-calendar index forms. The label form must match the
        // index+calendar form exactly.
        LocalDateTime wall = LocalDateTime.of(2026, 7, 2, 12, 0, 0);
        Calendar plus2 = Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+2"));

        PgResultSet rs = resultSet(Oids.TIMESTAMP, wall);
        assertTrue(rs.next());
        assertEquals(rs.getTimestamp(1, plus2), rs.getTimestamp("c", plus2));
        assertEquals(rs.getDate(1, plus2), rs.getDate("c", plus2));
        assertEquals(rs.getTime(1, plus2), rs.getTime("c", plus2));
        // And the calendar actually shifts the instant vs the default-zone getter (unless the JVM
        // default happens to be GMT+2's offset at this wall clock).
        if (!java.time.ZoneId.systemDefault().getRules().getOffset(wall).equals(ZoneOffset.ofHours(2))) {
            assertTrue(rs.getTimestamp("c").getTime()
                    != rs.getTimestamp("c", plus2).getTime());
        }
    }

    private static Timestamp withTimestampCalendar(LocalDateTime value, String zoneId) throws SQLException {
        return resultSetGetTs(Oids.TIMESTAMP, value, zoneId);
    }

    private static Timestamp resultSetGetTs(int typeOid, Object value, String zoneId) throws SQLException {
        PgResultSet rs = resultSet(typeOid, value);
        assertTrue(rs.next());
        return rs.getTimestamp(1, Calendar.getInstance(java.util.TimeZone.getTimeZone(zoneId)));
    }

    private static RowMetadata singleColumn(int typeOid) {
        ColumnMetadata column = new ColumnMetadata() {
            @Override
            public String name() {
                return "c";
            }

            @Override
            public int typeOid() {
                return typeOid;
            }

            @Override
            public int typeModifier() {
                return -1;
            }

            @Override
            public int tableOid() {
                return 0;
            }

            @Override
            public int columnAttributeNumber() {
                return 0;
            }
        };
        return new RowMetadata() {
            @Override
            public int columnCount() {
                return 1;
            }

            @Override
            public ColumnMetadata column(int columnIndex) {
                return column;
            }

            @Override
            public List<ColumnMetadata> columns() {
                return List.of(column);
            }

            @Override
            public int indexOf(String columnName) {
                return "c".equalsIgnoreCase(columnName) ? 1 : -1;
            }
        };
    }
}
