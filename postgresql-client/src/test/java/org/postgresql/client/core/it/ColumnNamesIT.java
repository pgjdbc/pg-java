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
 * Verifies result-column NAME metadata reported by a real PostgreSQL through {@link RowMetadata}
 * and {@link org.postgresql.client.core.ColumnMetadata}: aliases, default expression names, function
 * names, preserved table columns, identifier case folding and quoting, duplicate names, star
 * expansion, and availability of the RowDescription even for zero-row results (ADR-0006 for the
 * metadata API, ADR-0003 for the integration-test harness).
 *
 * <p>Metadata is captured at prime() time, so {@link PgResultStream#metadata()} is meaningful
 * immediately after execute() without advancing the stream.
 */
@Timeout(60)
class ColumnNamesIT extends AbstractPostgresIT {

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

    /** Executes {@code sql} and returns its column metadata, which is primed at execute() time. */
    private static RowMetadata meta(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata();
        }
    }

    @Test
    void aliasNames() {
        RowMetadata m = meta("SELECT 1 AS foo, 2 AS bar");
        assertEquals(2, m.columnCount());
        assertEquals("foo", m.column(1).name());
        assertEquals("bar", m.column(2).name());
    }

    @Test
    void defaultExpressionName() {
        RowMetadata m = meta("SELECT 1 + 1");
        assertEquals("?column?", m.column(1).name());
    }

    @Test
    void functionColumnName() {
        assertEquals("now", meta("SELECT now()").column(1).name());
        assertEquals("abs", meta("SELECT abs(-1)").column(1).name());
    }

    /** Drops and recreates the shared temp table so tests are order-independent on one session. */
    private static void createCnT() {
        connection.execute("DROP TABLE IF EXISTS cn_t").close();
        connection.execute("CREATE TEMP TABLE cn_t (id int, full_name text)").close();
    }

    @Test
    void tableColumnNamesPreserved() {
        createCnT();
        RowMetadata m = meta("SELECT id, full_name FROM cn_t");
        assertEquals(2, m.columnCount());
        assertEquals("id", m.column(1).name());
        assertEquals("full_name", m.column(2).name());
    }

    @Test
    void quotedAliasPreservesCase() {
        RowMetadata m = meta("SELECT 1 AS \"MixedCase\"");
        assertEquals("MixedCase", m.column(1).name());
    }

    @Test
    void unquotedAliasIsLowercased() {
        RowMetadata m = meta("SELECT 1 AS FooBar");
        assertEquals("foobar", m.column(1).name());
    }

    @Test
    void indexOfIsCaseInsensitive() {
        RowMetadata m = meta("SELECT 1 AS foo, 2 AS bar");
        assertEquals(1, m.indexOf("FOO"));
        assertEquals(2, m.indexOf("Bar"));
        assertEquals(-1, m.indexOf("missing"));
    }

    @Test
    void columnsListMatchesCount() {
        RowMetadata m = meta("SELECT 1 AS a, 2 AS b, 3 AS c");
        assertEquals(3, m.columnCount());
        assertEquals(3, m.columns().size());
        assertEquals(m.column(1).name(), m.columns().get(0).name());
    }

    @Test
    void duplicateColumnNames() {
        RowMetadata m = meta("SELECT 1 AS x, 2 AS x");
        assertEquals(2, m.columnCount());
        assertEquals("x", m.column(1).name());
        assertEquals("x", m.column(2).name());
        assertEquals(1, m.indexOf("x"));
    }

    @Test
    void starExpandsColumns() {
        createCnT();
        RowMetadata m = meta("SELECT * FROM cn_t");
        assertEquals(2, m.columnCount());
        assertEquals("id", m.column(1).name());
        assertEquals("full_name", m.column(2).name());
    }

    @Test
    void metadataAvailableForZeroRows() {
        createCnT();
        RowMetadata m = meta("SELECT id FROM cn_t WHERE false");
        assertEquals(1, m.columnCount());
        assertEquals("id", m.column(1).name());
    }
}
