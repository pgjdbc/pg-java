package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Verifies that the type OIDs reported in result metadata (from the RowDescription) match
 * PostgreSQL's well-known fixed OIDs. These OIDs are assigned in the catalog and are stable
 * across every PostgreSQL version forever, so they double as a contract for the metadata path
 * (ADR-0011, ADR-0003). Each assertion reads only the column metadata, so no row is required.
 */
@Timeout(60)
class OidMappingsIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** Returns the type OID of the first result column of {@code sql}, taken from the RowDescription. */
    private static int typeOid(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata().column(1).typeOid();
        }
    }

    @Test
    void scalarOids() {
        assertEquals(16, typeOid("SELECT true"), "bool");
        assertEquals(17, typeOid("SELECT '\\x00'::bytea"), "bytea");
        assertEquals(20, typeOid("SELECT 1::int8"), "int8");
        assertEquals(21, typeOid("SELECT 1::int2"), "int2");
        assertEquals(23, typeOid("SELECT 1::int4"), "int4");
        assertEquals(25, typeOid("SELECT 'x'::text"), "text");
        assertEquals(26, typeOid("SELECT 1::oid"), "oid");
        assertEquals(700, typeOid("SELECT 1::float4"), "float4");
        assertEquals(701, typeOid("SELECT 1::float8"), "float8");
        assertEquals(1043, typeOid("SELECT 'x'::varchar"), "varchar");
        assertEquals(1042, typeOid("SELECT 'x'::bpchar"), "bpchar");
        assertEquals(19, typeOid("SELECT 'x'::name"), "name");
        assertEquals(1700, typeOid("SELECT 1::numeric"), "numeric");
    }

    @Test
    void temporalOids() {
        assertEquals(1082, typeOid("SELECT now()::date"), "date");
        assertEquals(1083, typeOid("SELECT now()::time"), "time");
        assertEquals(1114, typeOid("SELECT now()::timestamp"), "timestamp");
        assertEquals(1184, typeOid("SELECT now()::timestamptz"), "timestamptz");
        assertEquals(1186, typeOid("SELECT '1h'::interval"), "interval");
        assertEquals(1266, typeOid("SELECT now()::timetz"), "timetz");
    }

    @Test
    void miscOids() {
        // A literal cast rather than gen_random_uuid(): the OID mapping is what is under
        // test, and the function only exists in core on PG 13+.
        assertEquals(2950, typeOid("SELECT '123e4567-e89b-12d3-a456-426614174000'::uuid"), "uuid");
        assertEquals(869, typeOid("SELECT '192.168.0.1'::inet"), "inet");
        assertEquals(650, typeOid("SELECT '10/8'::cidr"), "cidr");
        if (serverAtLeast(9, 2)) {
            assertEquals(114, typeOid("SELECT '{}'::json"), "json");
        }
        if (serverAtLeast(9, 4)) {
            assertEquals(3802, typeOid("SELECT '{}'::jsonb"), "jsonb");
        }
    }

    @Test
    void arrayOids() {
        assertEquals(1007, typeOid("SELECT '{1}'::int4[]"), "int4 array");
        assertEquals(1009, typeOid("SELECT '{a}'::text[]"), "text array");
    }

    @Test
    void rangeOids() {
        assumeServerAtLeast("range types", 9, 2);
        assertEquals(3904, typeOid("SELECT '[1,2)'::int4range"), "int4range");
        assertEquals(3906, typeOid("SELECT 'empty'::numrange"), "numrange");
        assertEquals(3926, typeOid("SELECT '[1,2)'::int8range"), "int8range");
    }

    @Test
    void crossCheckWithRegtype() {
        try (PgResultStream rs = connection.execute("SELECT 'int4'::regtype::oid")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(23L, rs.currentRow().getLong(1), "int4 regtype oid");
        }
        try (PgResultStream rs = connection.execute("SELECT 'text'::regtype::oid")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(25L, rs.currentRow().getLong(1), "text regtype oid");
        }
    }
}
