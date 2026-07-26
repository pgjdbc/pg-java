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
}
