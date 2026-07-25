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
 * Verifies that result metadata carries the per-column source-table identity that the backend
 * reports in RowDescription: the table OID (the source table's pg_class OID) and the column
 * attribute number (the 1-based attnum within that table), against a real PostgreSQL (ADR-0006,
 * ADR-0003).
 *
 * <p>A direct column reference reports its source table OID and attnum even when aliased or
 * reordered in the select list; expressions, literals, and computed columns report 0 for both.
 */
@Timeout(60)
class TableOidAndAttnumIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
        connection.execute("CREATE TEMP TABLE to_t (a int, b text, c bool)").close();
        connection.execute("CREATE TEMP TABLE to_u (x int)").close();
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** The metadata describing the columns produced by {@code sql}. */
    private static RowMetadata meta(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata();
        }
    }

    /** The pg_class OID of {@code name}, read via regclass. */
    private static long tableOid(String name) {
        try (PgResultStream rs = connection.execute("SELECT '" + name + "'::regclass::oid")) {
            rs.next();
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void tableColumnsReportTableOidAndAttnum() {
        long oid = tableOid("to_t");
        RowMetadata md = meta("SELECT a, b, c FROM to_t");
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(oid, Integer.toUnsignedLong(md.column(2).tableOid()));
        assertEquals(oid, Integer.toUnsignedLong(md.column(3).tableOid()));
        assertEquals(1, md.column(1).columnAttributeNumber());
        assertEquals(2, md.column(2).columnAttributeNumber());
        assertEquals(3, md.column(3).columnAttributeNumber());
    }

    @Test
    void attnumReflectsTablePositionNotSelectOrder() {
        RowMetadata md = meta("SELECT c, a FROM to_t");
        assertEquals(3, md.column(1).columnAttributeNumber());
        assertEquals(1, md.column(2).columnAttributeNumber());
    }

    @Test
    void expressionColumnsHaveZeroTableOid() {
        RowMetadata md = meta("SELECT 1, 'x'::text, a + 1 FROM to_t");
        assertEquals(0, md.column(1).tableOid());
        assertEquals(0, md.column(1).columnAttributeNumber());
        assertEquals(0, md.column(2).tableOid());
        assertEquals(0, md.column(3).tableOid());
        assertEquals(0, md.column(3).columnAttributeNumber());
    }

    @Test
    void starSelectPopulatesAllTableOids() {
        long oid = tableOid("to_t");
        RowMetadata md = meta("SELECT * FROM to_t");
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(oid, Integer.toUnsignedLong(md.column(2).tableOid()));
        assertEquals(oid, Integer.toUnsignedLong(md.column(3).tableOid()));
        assertEquals(1, md.column(1).columnAttributeNumber());
        assertEquals(2, md.column(2).columnAttributeNumber());
        assertEquals(3, md.column(3).columnAttributeNumber());
    }

    @Test
    void literalOnlySelectHasNoTable() {
        RowMetadata md = meta("SELECT 1 AS x, 2 AS y");
        assertEquals(0, md.column(1).tableOid());
        assertEquals(0, md.column(1).columnAttributeNumber());
        assertEquals(0, md.column(2).tableOid());
        assertEquals(0, md.column(2).columnAttributeNumber());
    }

    @Test
    void aliasedTableColumnStillReportsSource() {
        long oid = tableOid("to_t");
        RowMetadata md = meta("SELECT a AS renamed FROM to_t");
        assertEquals("renamed", md.column(1).name());
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(1, md.column(1).columnAttributeNumber());
    }

    @Test
    void joinColumnsReportTheirOwnTables() {
        long oidT = tableOid("to_t");
        long oidU = tableOid("to_u");
        RowMetadata md = meta("SELECT to_t.a, to_u.x FROM to_t, to_u");
        assertEquals(oidT, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(oidU, Integer.toUnsignedLong(md.column(2).tableOid()));
    }
}
