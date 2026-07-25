package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Types;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.Oids;

class PgTypesTest {

    @Test
    void mapsScalarTypes() {
        assertEquals(Types.INTEGER, PgTypes.sqlType(Oids.INT4));
        assertEquals(Types.BIGINT, PgTypes.sqlType(Oids.INT8));
        assertEquals(Types.TIMESTAMP, PgTypes.sqlType(Oids.TIMESTAMP));
    }

    @Test
    void recognizesArrayTypes() {
        assertEquals(Types.ARRAY, PgTypes.sqlType(Oids.INT4_ARRAY));
        assertEquals(Types.ARRAY, PgTypes.sqlType(Oids.TIMESTAMP_ARRAY));
        assertEquals(Oids.INT4, PgTypes.arrayElementOid(Oids.INT4_ARRAY));
        assertEquals(Oids.TEXT, PgTypes.arrayElementOid(Oids.TEXT_ARRAY));
        assertEquals(Oids.UNSPECIFIED, PgTypes.arrayElementOid(Oids.INT4));
    }

    @Test
    void namesArraysAndRanges() {
        assertEquals("_int4", PgTypes.typeName(Oids.INT4_ARRAY));
        assertEquals("int4range", PgTypes.typeName(Oids.INT4RANGE));
        assertEquals("tstzmultirange", PgTypes.typeName(Oids.TSTZMULTIRANGE));
    }

    @Test
    void mapsSqlTypesToOidsForTypedNull() {
        assertEquals(Oids.INT4, PgTypes.oidForSqlType(Types.INTEGER));
        assertEquals(Oids.INT8, PgTypes.oidForSqlType(Types.BIGINT));
        assertEquals(Oids.BOOL, PgTypes.oidForSqlType(Types.BOOLEAN));
        assertEquals(Oids.VARCHAR, PgTypes.oidForSqlType(Types.VARCHAR));
        assertEquals(Oids.TIMESTAMPTZ, PgTypes.oidForSqlType(Types.TIMESTAMP_WITH_TIMEZONE));
        assertEquals(Oids.BYTEA, PgTypes.oidForSqlType(Types.VARBINARY));
        assertEquals(Oids.UNSPECIFIED, PgTypes.oidForSqlType(Types.OTHER));
    }

    @Test
    void resolvesElementOidsForCreateArrayOf() {
        assertEquals(Oids.INT4, PgTypes.oidForName("int4"));
        assertEquals(Oids.INT4, PgTypes.oidForName("integer")); // SQL alias
        assertEquals(Oids.INT8, PgTypes.oidForName("BIGINT")); // case-insensitive
        assertEquals(Oids.TEXT, PgTypes.oidForName("text"));
        assertEquals(Oids.TIMESTAMPTZ, PgTypes.oidForName("timestamptz"));
        assertEquals(Oids.INT4, PgTypes.oidForName("_int4")); // leading underscore ignored
        assertEquals(Oids.UNSPECIFIED, PgTypes.oidForName("no_such_type"));
    }
}
