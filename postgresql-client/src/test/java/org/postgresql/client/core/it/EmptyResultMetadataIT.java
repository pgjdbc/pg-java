package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
 * Verifies the result metadata exposed for statements that produce no result columns:
 * DDL, INSERT/UPDATE/DELETE without RETURNING, SET, and the empty query string. The driver
 * never returns a null metadata; instead it falls back to the SimpleRowMetadata.EMPTY
 * sentinel, so these commands report a non-null metadata with columnCount()==0, an empty
 * columns() list, and indexOf(anything)==-1 (ADR-0006, ADR-0003).
 */
@Timeout(60)
class EmptyResultMetadataIT extends AbstractPostgresIT {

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

    /** Runs {@code sql} and returns the result metadata, closing the stream. */
    private static RowMetadata meta(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata();
        }
    }

    @Test
    void ddlHasEmptyMetadata() {
        // Own table name (plain CREATE) so it does not collide with the IF NOT EXISTS erm_t
        // that the INSERT/UPDATE/DELETE tests share on the same connection.
        RowMetadata m = meta("CREATE TEMP TABLE erm_ddl (id int)");
        assertEquals(0, m.columnCount());
        assertTrue(m.columns().isEmpty());
    }

    @Test
    void insertWithoutReturningHasEmptyMetadata() {
        meta("CREATE TEMP TABLE IF NOT EXISTS erm_t (id int)");
        assertEquals(0, meta("INSERT INTO erm_t VALUES (1)").columnCount());
    }

    @Test
    void updateWithoutReturningHasEmptyMetadata() {
        meta("CREATE TEMP TABLE IF NOT EXISTS erm_t (id int)");
        assertEquals(0, meta("UPDATE erm_t SET id = id").columnCount());
    }

    @Test
    void deleteWithoutReturningHasEmptyMetadata() {
        meta("CREATE TEMP TABLE IF NOT EXISTS erm_t (id int)");
        assertEquals(0, meta("DELETE FROM erm_t").columnCount());
    }

    @Test
    void setCommandHasEmptyMetadata() {
        assertEquals(0, meta("SET statement_timeout = 0").columnCount());
    }

    @Test
    void emptyQueryHasEmptyMetadata() {
        // An empty query string yields an EmptyQueryResponse, which carries no result columns.
        assertEquals(0, meta("").columnCount());
    }

    @Test
    void emptyMetadataIndexOfReturnsMinusOne() {
        RowMetadata m = meta("CREATE TEMP TABLE IF NOT EXISTS erm_t3 (id int)");
        assertEquals(-1, m.indexOf("anything"));
    }

    @Test
    void selectStillHasColumns_contrast() {
        // Sanity check that the helper sees real columns: only no-column commands are empty.
        assertEquals(1, meta("SELECT 1 AS x").columnCount());
    }

    @Test
    void metadataNonNull() {
        // The driver uses an EMPTY sentinel, never null, even for column-less commands.
        assertNotNull(meta("CREATE TEMP TABLE erm_t2 (a int)"));
    }
}
