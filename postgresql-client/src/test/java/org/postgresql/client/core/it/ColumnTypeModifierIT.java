package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
 * Verifies the raw column type modifier (PostgreSQL atttypmod) surfaced through
 * {@link org.postgresql.client.core.ColumnMetadata#typeModifier()} against a real server
 * (ADR-0006 metadata exposure, ADR-0003 Testcontainers integration tests).
 *
 * <p>atttypmod is the server's internal, type-specific length/precision encoding (VARHDRSZ
 * is 4): varchar(n)/char(n) store {@code n + 4}; numeric(p,s) stores
 * {@code ((p << 16) | s) + 4}; timestamp(p)/time(p) store just the fractional-seconds
 * precision {@code p}; and unconstrained types report {@code -1}. These tests pin that
 * encoding rather than any decoded view so the raw value passes through faithfully.
 */
@Timeout(60)
class ColumnTypeModifierIT extends AbstractPostgresIT {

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

    /** Executes {@code sql} and returns the type modifier of the first (1-based) result column. */
    private static int typmod(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            RowMetadata meta = rs.metadata();
            return meta.column(1).typeModifier();
        }
    }

    @Test
    void varcharLengthModifier() {
        assertEquals(14, typmod("SELECT 'x'::varchar(10)"));
        assertEquals(259, typmod("SELECT 'x'::varchar(255)"));
    }

    @Test
    void charLengthModifier() {
        assertEquals(9, typmod("SELECT 'x'::char(5)"));
        assertEquals(7, typmod("SELECT 'x'::bpchar(3)"));
    }

    @Test
    void numericPrecisionScaleModifier() {
        int t = typmod("SELECT 1.0::numeric(10,2)");
        assertEquals(655366, t);
        assertEquals(10, ((t - 4) >> 16) & 0xFFFF);
        assertEquals(2, (t - 4) & 0xFFFF);
    }

    @Test
    void numericScaleZero() {
        int t = typmod("SELECT 1::numeric(5,0)");
        assertEquals(327684, t);
        assertEquals(5, ((t - 4) >> 16) & 0xFFFF);
        assertEquals(0, (t - 4) & 0xFFFF);
    }

    @Test
    void unconstrainedTypesHaveNoModifier() {
        assertEquals(-1, typmod("SELECT 'x'::text"));
        assertEquals(-1, typmod("SELECT 1::int4"));
        assertEquals(-1, typmod("SELECT 1::numeric"));
        assertEquals(-1, typmod("SELECT 'x'::varchar"));
    }

    @Test
    void tableColumnModifiers() {
        connection
                .execute("CREATE TEMP TABLE ctm (a varchar(20), b numeric(8,3), c text)")
                .close();
        try (PgResultStream rs = connection.execute("SELECT a, b, c FROM ctm")) {
            RowMetadata meta = rs.metadata();
            assertEquals(24, meta.column(1).typeModifier());
            assertEquals(((8 << 16) | 3) + 4, meta.column(2).typeModifier());
            assertEquals(-1, meta.column(3).typeModifier());
        }
    }

    @Test
    void timestampPrecisionModifier() {
        int t = typmod("SELECT now()::timestamp(3)");
        assertTrue(t >= 0, "timestamp(3) should carry a fractional-seconds precision modifier");
        assertNotEquals(-1, t);
        assertEquals(3, t);
        assertEquals(-1, typmod("SELECT now()::timestamp"));
    }
}
