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
import org.postgresql.client.core.RowMetadata;

/**
 * Verifies ARRAY column metadata reported in the RowDescription: array type OIDs, array column
 * names, the table reference (tableOid/attnum) on table-backed array columns, and the type
 * modifier carried by element-typmod arrays. Where {@link OidMappingsIT} pins single-column
 * scalar OID mappings and {@link ColumnTypeOidsIT} exercises per-column and server-computed
 * OIDs, this class focuses specifically on the array-type metadata path (ADR-0011, ADR-0006,
 * ADR-0003). Each array type has its own fixed catalog OID, stable across every PostgreSQL
 * version, so these assertions double as a contract for the metadata path. Every assertion reads
 * only column metadata available immediately after execute(), so no row data is fetched except
 * where a value (the table OID) is selected explicitly.
 */
@Timeout(60)
class ArrayColumnMetadataIT extends AbstractPostgresIT {

    // Well-known fixed array catalog OIDs, stable across every PostgreSQL version.
    private static final int BOOL_ARRAY = 1000;
    private static final int INT4_ARRAY = 1007;
    private static final int INT8_ARRAY = 1016;
    private static final int TEXT_ARRAY = 1009;
    private static final int VARCHAR_ARRAY = 1015;
    private static final int NUMERIC_ARRAY = 1231;
    private static final int FLOAT8_ARRAY = 1022;
    private static final int DATE_ARRAY = 1182;
    private static final int TIMESTAMP_ARRAY = 1115;
    private static final int UUID_ARRAY = 2951;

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

    /** Returns the RowDescription metadata for {@code sql}, read right after execute(). */
    private static RowMetadata meta(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata();
        }
    }

    /** Returns the type OID of the first result column of {@code sql}, taken from the RowDescription. */
    private static int oid(String sql) {
        return meta(sql).column(1).typeOid();
    }

    /** Returns the catalog OID of the table named by {@code regclass}, as an unsigned long. */
    private static long tableOid(String regclass) {
        try (PgResultStream rs = connection.execute("SELECT '" + regclass + "'::regclass::oid")) {
            assertTrue(rs.next(), "expected one row for regclass oid");
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void scalarArrayOids() {
        assertEquals(INT4_ARRAY, oid("SELECT '{1}'::int4[]"), "int4[]");
        assertEquals(INT8_ARRAY, oid("SELECT '{1}'::int8[]"), "int8[]");
        assertEquals(TEXT_ARRAY, oid("SELECT '{a}'::text[]"), "text[]");
        assertEquals(BOOL_ARRAY, oid("SELECT '{t}'::bool[]"), "bool[]");
        assertEquals(NUMERIC_ARRAY, oid("SELECT '{1}'::numeric[]"), "numeric[]");
        assertEquals(FLOAT8_ARRAY, oid("SELECT '{1}'::float8[]"), "float8[]");
    }

    @Test
    void temporalArrayOids() {
        assertEquals(DATE_ARRAY, oid("SELECT '{2021-01-01}'::date[]"), "date[]");
        assertEquals(TIMESTAMP_ARRAY, oid("SELECT '{}'::timestamp[]"), "timestamp[]");
        assertEquals(UUID_ARRAY, oid("SELECT ARRAY['123e4567-e89b-12d3-a456-426614174000'::uuid]"), "uuid[]");
    }

    @Test
    void arrayColumnName() {
        assertEquals("nums", meta("SELECT '{1,2}'::int4[] AS nums").column(1).name(), "aliased array column");
        // An unaliased ARRAY[...] constructor is named "array" by PostgreSQL.
        assertEquals("array", meta("SELECT ARRAY[1,2]").column(1).name(), "array constructor default name");
    }

    @Test
    void tableArrayColumns() {
        connection.execute("CREATE TEMP TABLE acm (tags text[], scores int4[])").close();
        long oid = tableOid("acm");

        RowMetadata m = meta("SELECT tags, scores FROM acm");

        assertEquals(TEXT_ARRAY, m.column(1).typeOid(), "tags text[]");
        assertEquals(oid, Integer.toUnsignedLong(m.column(1).tableOid()), "tags tableOid");
        assertEquals(1, m.column(1).columnAttributeNumber(), "tags attnum");

        assertEquals(INT4_ARRAY, m.column(2).typeOid(), "scores int4[]");
        assertEquals(oid, Integer.toUnsignedLong(m.column(2).tableOid()), "scores tableOid");
        assertEquals(2, m.column(2).columnAttributeNumber(), "scores attnum");
    }

    @Test
    void multiDimArraySameOid() {
        // Multi-dimensional arrays share the same array type OID as their 1-D counterpart.
        assertEquals(INT4_ARRAY, oid("SELECT '{{1,2},{3,4}}'::int4[]"), "2-D int4[]");
    }

    @Test
    void arrayAggReturnsArrayOid() {
        // array_agg of int4 produces int4[].
        assertEquals(INT4_ARRAY, oid("SELECT array_agg(g) FROM generate_series(1,3) g"), "array_agg(int4)");
    }

    @Test
    void varcharArrayTypmod() {
        // An array carries the element type modifier: varchar(10) -> atttypmod 10 + 4 = 14.
        RowMetadata m = meta("SELECT '{a}'::varchar(10)[]");
        assertEquals(VARCHAR_ARRAY, m.column(1).typeOid(), "varchar[]");
        int typmod = m.column(1).typeModifier();
        assertTrue(
                typmod == 14 || typmod == -1, "varchar(10)[] typmod should be 14 (element n+4) or -1, was " + typmod);
        assertEquals(14, typmod, "varchar(10)[] reports element typmod 14");
    }
}
