package org.postgresql.client.jdbc.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Types;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.Oids;

class JdbcTypesTest {

    @Test
    void mapsScalarTypes() {
        assertEquals(Types.INTEGER, JdbcTypes.sqlType(Oids.INT4));
        assertEquals(Types.BIGINT, JdbcTypes.sqlType(Oids.INT8));
        assertEquals(Types.TIMESTAMP, JdbcTypes.sqlType(Oids.TIMESTAMP));
    }

    @Test
    void recognizesArrayTypes() {
        assertEquals(Types.ARRAY, JdbcTypes.sqlType(Oids.INT4_ARRAY));
        assertEquals(Types.ARRAY, JdbcTypes.sqlType(Oids.TIMESTAMP_ARRAY));
        assertEquals(Oids.INT4, JdbcTypes.arrayElementOid(Oids.INT4_ARRAY));
        assertEquals(Oids.TEXT, JdbcTypes.arrayElementOid(Oids.TEXT_ARRAY));
        assertEquals(Oids.UNSPECIFIED, JdbcTypes.arrayElementOid(Oids.INT4));
    }

    @Test
    void namesArraysAndRanges() {
        assertEquals("_int4", JdbcTypes.typeName(Oids.INT4_ARRAY));
        assertEquals("int4range", JdbcTypes.typeName(Oids.INT4RANGE));
        assertEquals("tstzmultirange", JdbcTypes.typeName(Oids.TSTZMULTIRANGE));
    }

    @Test
    void mapsSqlTypesToOidsForTypedNull() {
        assertEquals(Oids.INT4, JdbcTypes.oidForSqlType(Types.INTEGER));
        assertEquals(Oids.INT8, JdbcTypes.oidForSqlType(Types.BIGINT));
        assertEquals(Oids.BOOL, JdbcTypes.oidForSqlType(Types.BOOLEAN));
        assertEquals(Oids.VARCHAR, JdbcTypes.oidForSqlType(Types.VARCHAR));
        assertEquals(Oids.TIMESTAMPTZ, JdbcTypes.oidForSqlType(Types.TIMESTAMP_WITH_TIMEZONE));
        assertEquals(Oids.BYTEA, JdbcTypes.oidForSqlType(Types.VARBINARY));
        assertEquals(Oids.UNSPECIFIED, JdbcTypes.oidForSqlType(Types.OTHER));
    }

    @Test
    void resolvesElementOidsForCreateArrayOf() {
        assertEquals(Oids.INT4, JdbcTypes.oidForName("int4"));
        assertEquals(Oids.INT4, JdbcTypes.oidForName("integer")); // SQL alias
        assertEquals(Oids.INT8, JdbcTypes.oidForName("BIGINT")); // case-insensitive
        assertEquals(Oids.TEXT, JdbcTypes.oidForName("text"));
        assertEquals(Oids.TIMESTAMPTZ, JdbcTypes.oidForName("timestamptz"));
        assertEquals(Oids.INT4, JdbcTypes.oidForName("_int4")); // leading underscore ignored
        assertEquals(Oids.UNSPECIFIED, JdbcTypes.oidForName("no_such_type"));
    }

    /**
     * The temporal display sizes are the widest literal each type can print, so they move with the
     * declared fractional-seconds precision. The numbers here are what the server actually produces:
     * {@code time} is {@code 00:00:00} plus the fraction, {@code timetz} adds {@code +11:30}, and the
     * timestamps add a 13-character date and a space in front.
     */
    @Test
    void temporalDisplaySizeFollowsTheDeclaredPrecision() {
        assertEquals(8, JdbcTypes.displaySize(Oids.TIME, 0));
        assertEquals(12, JdbcTypes.displaySize(Oids.TIME, 3));
        assertEquals(15, JdbcTypes.displaySize(Oids.TIME, -1));
        assertEquals(21, JdbcTypes.displaySize(Oids.TIMETZ, -1));
        assertEquals(29, JdbcTypes.displaySize(Oids.TIMESTAMP, -1));
        assertEquals(35, JdbcTypes.displaySize(Oids.TIMESTAMPTZ, 6));
    }

    /** A time(1) prints two fractional digits, not one, so its width is not simply typmod + 1. */
    @Test
    void timeWithPrecisionOnePrintsTwoDigits() {
        assertEquals(8 + 3, JdbcTypes.displaySize(Oids.TIME, 1));
    }

    @Test
    void temporalScaleDefaultsToSixWhenUndeclared() {
        assertEquals(3, JdbcTypes.scale(Oids.TIME, 3));
        assertEquals(6, JdbcTypes.scale(Oids.TIMETZ, -1));
        assertEquals(6, JdbcTypes.scale(Oids.TIMESTAMP, -1));
        assertEquals(6, JdbcTypes.scale(Oids.TIMESTAMPTZ, 6));
    }

    /** typmod carries the length plus a 4-byte header; an undeclared length is unbounded. */
    @Test
    void characterTypesReportTheirDeclaredLength() {
        assertEquals(5, JdbcTypes.displaySize(Oids.BPCHAR, 9));
        assertEquals(5, JdbcTypes.displaySize(Oids.VARCHAR, 9));
        assertEquals(JdbcTypes.UNKNOWN_LENGTH, JdbcTypes.displaySize(Oids.VARCHAR, -1));
        assertEquals(JdbcTypes.UNKNOWN_LENGTH, JdbcTypes.displaySize(Oids.TEXT, -1));
        assertEquals(JdbcTypes.UNKNOWN_LENGTH, JdbcTypes.displaySize(Oids.BYTEA, -1));
        assertEquals(JdbcTypes.UNKNOWN_LENGTH, JdbcTypes.displaySize(Oids.INET, -1));
    }

    /** Sign plus digits, plus a decimal point only when the type has a fractional part. */
    @Test
    void numericDisplaySizeCountsTheSignAndPoint() {
        assertEquals(8, JdbcTypes.displaySize(Oids.NUMERIC, ((6 << 16) | 4) + 4));
        assertEquals(7, JdbcTypes.displaySize(Oids.NUMERIC, ((6 << 16) | 0) + 4));
        assertEquals(131089, JdbcTypes.displaySize(Oids.NUMERIC, -1));
    }

    /**
     * getColumnClassName has to name the class getObject actually returns. int2 decodes to Short, so
     * reporting Integer here (as pgjdbc does, because its getObject returns Integer) would describe
     * a driver that is not this one.
     */
    /**
     * createArrayOf takes a type name from the caller, who may write PostgreSQL's spelling or SQL's.
     * A declared length is part of neither: it says how wide the type is, not which type it is.
     */
    @Test
    void oidForNameAcceptsTheAnsiSpellings() {
        assertEquals(Oids.FLOAT8, JdbcTypes.oidForName("double precision"));
        assertEquals(Oids.VARCHAR, JdbcTypes.oidForName("character varying"));
        assertEquals(Oids.VARCHAR, JdbcTypes.oidForName("character varying(8)"));
        assertEquals(Oids.BPCHAR, JdbcTypes.oidForName("character(3)"));
        assertEquals(Oids.NUMERIC, JdbcTypes.oidForName("numeric(10,2)"));
        assertEquals(Oids.TIME, JdbcTypes.oidForName("time without time zone"));
        assertEquals(Oids.TIMETZ, JdbcTypes.oidForName("time with time zone"));
        assertEquals(Oids.TIMESTAMP, JdbcTypes.oidForName("TIMESTAMP WITHOUT TIME ZONE"));
        assertEquals(Oids.TIMESTAMPTZ, JdbcTypes.oidForName("timestamp  with  time  zone"));
        assertEquals(Oids.TIMESTAMPTZ, JdbcTypes.oidForName("timestamptz"));
        assertEquals(Oids.UNSPECIFIED, JdbcTypes.oidForName("no_such_type"));
    }

    @Test
    void classNameMatchesWhatGetObjectReturns() {
        assertEquals(Short.class.getName(), JdbcTypes.className(Oids.INT2));
        assertEquals(Integer.class.getName(), JdbcTypes.className(Oids.INT4));
        assertEquals(Long.class.getName(), JdbcTypes.className(Oids.INT8));

        // getObject hands back the java.sql temporal types, not the java.time ones the codecs
        // decode to -- getObject(col, Class) is how a caller asks for those.
        assertEquals(java.sql.Date.class.getName(), JdbcTypes.className(Oids.DATE));
        assertEquals(java.sql.Time.class.getName(), JdbcTypes.className(Oids.TIME));
        assertEquals(java.sql.Time.class.getName(), JdbcTypes.className(Oids.TIMETZ));
        assertEquals(java.sql.Timestamp.class.getName(), JdbcTypes.className(Oids.TIMESTAMP));
        assertEquals(java.sql.Timestamp.class.getName(), JdbcTypes.className(Oids.TIMESTAMPTZ));
    }
}
