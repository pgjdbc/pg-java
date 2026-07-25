package org.postgresql.client.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OidsTest {

    @Test
    void coreScalarOids() {
        assertEquals(16, Oids.BOOL);
        assertEquals(17, Oids.BYTEA);
        assertEquals(20, Oids.INT8);
        assertEquals(21, Oids.INT2);
        assertEquals(23, Oids.INT4);
        assertEquals(25, Oids.TEXT);
        assertEquals(26, Oids.OID);
        assertEquals(700, Oids.FLOAT4);
        assertEquals(701, Oids.FLOAT8);
        assertEquals(1043, Oids.VARCHAR);
        assertEquals(1700, Oids.NUMERIC);
    }

    @Test
    void temporalOids() {
        assertEquals(1082, Oids.DATE);
        assertEquals(1083, Oids.TIME);
        assertEquals(1114, Oids.TIMESTAMP);
        assertEquals(1184, Oids.TIMESTAMPTZ);
        assertEquals(1186, Oids.INTERVAL);
        assertEquals(1266, Oids.TIMETZ);
    }

    @Test
    void miscWellKnownOids() {
        assertEquals(114, Oids.JSON);
        assertEquals(3802, Oids.JSONB);
        assertEquals(2950, Oids.UUID);
        assertEquals(869, Oids.INET);
        assertEquals(705, Oids.UNKNOWN);
        assertEquals(0, Oids.UNSPECIFIED);
    }

    @Test
    void arrayOids() {
        assertEquals(1000, Oids.BOOL_ARRAY);
        assertEquals(1007, Oids.INT4_ARRAY);
        assertEquals(1009, Oids.TEXT_ARRAY);
        assertEquals(2951, Oids.UUID_ARRAY);
    }
}
