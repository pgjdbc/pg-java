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
 * Verifies the result-column metadata reported for anonymous RECORD values and row expressions.
 *
 * <p>A {@code ROW(...)} constructor or a parenthesized tuple yields PostgreSQL's pseudo-type
 * {@code record} (OID 2249), which is the fixed catalog OID for an anonymous composite. A
 * whole-row reference to a real (or temp) table instead reports that table's named rowtype OID,
 * not the anonymous record OID. These OIDs come straight from the RowDescription, so they double
 * as a contract for the metadata path (ADR-0011, ADR-0006, ADR-0003).
 */
@Timeout(60)
class RecordCompositeMetadataIT extends AbstractPostgresIT {

    /** Fixed catalog OID of the anonymous composite pseudo-type {@code record}. */
    private static final int RECORD_OID = 2249;

    /** Fixed catalog OID of the {@code record} array type {@code _record}. */
    private static final int RECORD_ARRAY_OID = 2287;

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

    /** Returns the result metadata (from the RowDescription) for {@code sql}. */
    private static RowMetadata meta(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata();
        }
    }

    /** Runs a statement that returns no rows (e.g. DDL), draining it fully. */
    private static void run(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            while (rs.next()) {
                // drain
            }
        }
    }

    @Test
    void rowExpressionIsRecord() {
        assertEquals(RECORD_OID, meta("SELECT ROW(1, 'a', true)").column(1).typeOid(), "ROW() is record");
    }

    @Test
    void parenthesizedTupleIsRecord() {
        assertEquals(RECORD_OID, meta("SELECT (1, 2)").column(1).typeOid(), "parenthesized tuple is record");
    }

    @Test
    void recordColumnName() {
        assertEquals("r", meta("SELECT ROW(1,2) AS r").column(1).name(), "aliased record column name");
        assertEquals("row", meta("SELECT ROW(1,2)").column(1).name(), "default record column name");
    }

    @Test
    void multipleRecordColumns() {
        RowMetadata meta = meta("SELECT ROW(1) AS a, ROW('x') AS b");
        assertEquals(2, meta.columnCount(), "two record columns");
        assertEquals(RECORD_OID, meta.column(1).typeOid(), "first column is record");
        assertEquals(RECORD_OID, meta.column(2).typeOid(), "second column is record");
        assertEquals("a", meta.column(1).name(), "first column name");
        assertEquals("b", meta.column(2).name(), "second column name");
    }

    @Test
    void subqueryWholeRowRecord() {
        run("CREATE TEMP TABLE rc_t (x int, y int)");
        var column = meta("SELECT t FROM rc_t t").column(1);
        // A whole-row reference reports the table's named rowtype OID, not the anonymous record OID.
        assertTrue(column.typeOid() > 0, "named rowtype OID is positive");
        assertNotEquals(RECORD_OID, column.typeOid(), "named rowtype is not anonymous record");
        assertEquals("t", column.name(), "whole-row column name");
    }

    @Test
    void nestedRecord() {
        // The outer value is still an anonymous record regardless of the nested ROW().
        assertEquals(RECORD_OID, meta("SELECT ROW(1, ROW(2,3))").column(1).typeOid(), "outer is record");
    }

    @Test
    void arrayOfRecordsIsNotPlainRecord() {
        int typeOid = meta("SELECT ARRAY[ROW(1,2)]").column(1).typeOid();
        // The array of records is _record (2287), which is distinct from the element record type.
        assertEquals(RECORD_ARRAY_OID, typeOid, "array of records is _record");
        assertNotEquals(RECORD_OID, typeOid, "array type is not plain record");
        assertTrue(typeOid > 0, "array type OID is positive");
    }
}
