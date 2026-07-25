package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.RowMetadata;

/**
 * Verifies per-column type OIDs in multi-column result sets and the OIDs PostgreSQL derives for
 * expression, aggregate, CASE, COALESCE, cast, and NULL-literal columns. Where {@link OidMappingsIT}
 * pins the single-column scalar OID mappings, this class exercises the RowDescription metadata path
 * across every column of a row and across server-computed result types (ADR-0011, ADR-0006,
 * ADR-0003). Each assertion reads only the column metadata that is available immediately after
 * execute(), so no row data needs to be fetched.
 */
@Timeout(60)
class ColumnTypeOidsIT extends AbstractPostgresIT {

    // Well-known fixed catalog OIDs, stable across every PostgreSQL version.
    private static final int BOOL = 16;
    private static final int INT8 = 20;
    private static final int INT4 = 23;
    private static final int TEXT = 25;
    private static final int FLOAT8 = 701;
    private static final int NUMERIC = 1700;
    private static final int TIMESTAMP = 1114;
    private static final int INT4_ARRAY = 1007;
    private static final int TEXT_ARRAY = 1009;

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

    @Test
    void multiColumnMixedOids() {
        RowMetadata m = meta("SELECT 1::int4, 'x'::text, true, 3.5::float8");
        assertEquals(4, m.columnCount(), "column count");
        assertEquals(INT4, m.column(1).typeOid(), "int4");
        assertEquals(TEXT, m.column(2).typeOid(), "text");
        assertEquals(BOOL, m.column(3).typeOid(), "bool");
        assertEquals(FLOAT8, m.column(4).typeOid(), "float8");
    }

    @Test
    void expressionResultOids() {
        assertEquals(INT4, meta("SELECT 1 + 1").column(1).typeOid(), "int4 + int4");
        assertEquals(INT8, meta("SELECT 1::int8 + 1").column(1).typeOid(), "int8 + int4");
        assertEquals(TEXT, meta("SELECT 'a' || 'b'").column(1).typeOid(), "text concat");
        assertEquals(NUMERIC, meta("SELECT 2.0 * 3").column(1).typeOid(), "numeric product");
        assertEquals(BOOL, meta("SELECT 1 = 1").column(1).typeOid(), "equality");
    }

    @Test
    void aggregateOids() {
        assertEquals(INT8, meta("SELECT count(*)").column(1).typeOid(), "count");
        assertEquals(
                INT8,
                meta("SELECT sum(g) FROM generate_series(1,3) g").column(1).typeOid(),
                "sum(int4)");
        assertEquals(
                NUMERIC,
                meta("SELECT avg(g) FROM generate_series(1,3) g").column(1).typeOid(),
                "avg(int4)");
        assertEquals(TEXT, meta("SELECT max('a'::text)").column(1).typeOid(), "max(text)");
    }

    @Test
    void arrayColumnOids() {
        RowMetadata m = meta("SELECT '{1}'::int4[], '{a}'::text[]");
        assertEquals(INT4_ARRAY, m.column(1).typeOid(), "int4[]");
        assertEquals(TEXT_ARRAY, m.column(2).typeOid(), "text[]");
    }

    @Test
    void tableColumnOids() {
        connection.execute("CREATE TEMP TABLE cto (a int, b text, c timestamp)").close();
        RowMetadata m = meta("SELECT a, b, c FROM cto");
        assertEquals(INT4, m.column(1).typeOid(), "a int");
        assertEquals(TEXT, m.column(2).typeOid(), "b text");
        assertEquals(TIMESTAMP, m.column(3).typeOid(), "c timestamp");
    }

    @Test
    void caseExpressionOid() {
        assertEquals(
                INT4, meta("SELECT CASE WHEN true THEN 1 ELSE 2 END").column(1).typeOid(), "int4 case");
        assertEquals(
                TEXT,
                meta("SELECT CASE WHEN true THEN 'x' ELSE 'y' END").column(1).typeOid(),
                "text case");
    }

    @Test
    void coalesceOid() {
        assertEquals(INT4, meta("SELECT coalesce(NULL::int4, 1)").column(1).typeOid(), "coalesce int4");
    }

    @Test
    void castChangesOid() {
        RowMetadata m = meta("SELECT 1::int4, 1::int8, 1::numeric, 1::text");
        assertEquals(INT4, m.column(1).typeOid(), "int4 cast");
        assertEquals(INT8, m.column(2).typeOid(), "int8 cast");
        assertEquals(NUMERIC, m.column(3).typeOid(), "numeric cast");
        assertEquals(TEXT, m.column(4).typeOid(), "text cast");
    }

    @Test
    void nullLiteralOid() {
        // PG 10 started coercing untyped output columns to text (25); older servers report
        // the raw unknown pseudo-type (705).
        int expected = serverAtLeast(10, 0) ? TEXT : 705;
        assertEquals(expected, meta("SELECT NULL").column(1).typeOid(), "untyped NULL literal");
    }
}
