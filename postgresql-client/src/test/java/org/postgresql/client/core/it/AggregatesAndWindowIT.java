package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises SQL aggregation against a real PostgreSQL: plain aggregate functions, GROUP BY/HAVING,
 * ordered-set and FILTER/DISTINCT variants, and the window-function family (row_number, rank,
 * dense_rank, and partitioned sums). Each query is run through the shared cursor and its decoded
 * values are checked against the server's own computation (ADR-0003).
 */
@Timeout(60)
class AggregatesAndWindowIT extends AbstractPostgresIT {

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

    @Test
    void basicAggregates() {
        try (PgResultStream rs =
                connection.execute("SELECT count(*), sum(g), avg(g), min(g), max(g) FROM generate_series(1,10) g")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(10L, rs.currentRow().getLong(1));
            assertEquals(55L, rs.currentRow().getLong(2));
            assertEquals(5.5, rs.currentRow().getDouble(3), 1e-9);
            assertEquals(1, rs.currentRow().getInt(4));
            assertEquals(10, rs.currentRow().getInt(5));
        }
    }

    @Test
    void groupByHaving() {
        List<String> rows = connection
                .execute("SELECT k, count(*) AS c FROM (VALUES ('a'),('a'),('b'),('c'),('c'),('c')) v(k) "
                        + "GROUP BY k HAVING count(*) >= 2 ORDER BY k")
                .map(row -> row.getString(1) + "=" + row.getLong(2));
        assertEquals(List.of("a=2", "c=3"), rows);
    }

    @Test
    void arrayAggAndStringAgg() {
        try (PgResultStream rs =
                connection.execute("SELECT string_agg(g::text, ',' ORDER BY g) FROM generate_series(1,4) g")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals("1,2,3,4", rs.currentRow().getString(1));
        }
        try (PgResultStream rs = connection.execute("SELECT array_agg(g ORDER BY g) FROM generate_series(1,3) g")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(List.of(1, 2, 3), rs.currentRow().getObject(1));
        }
    }

    @Test
    void rowNumberWindow() {
        List<String> rows = connection
                .execute("SELECT g, row_number() OVER (ORDER BY g DESC) FROM generate_series(1,3) g ORDER BY g")
                .map(row -> row.getInt(1) + ":" + row.getLong(2));
        assertEquals(List.of("1:3", "2:2", "3:1"), rows);
    }

    @Test
    void rankAndDenseRank() {
        List<String> rows = connection
                .execute("SELECT v, rank() OVER (ORDER BY v), dense_rank() OVER (ORDER BY v) "
                        + "FROM (VALUES (10),(10),(20)) t(v) ORDER BY v")
                .map(row -> row.getInt(1) + ":" + row.getLong(2) + ":" + row.getLong(3));
        assertEquals(List.of("10:1:1", "10:1:1", "20:3:2"), rows);
    }

    @Test
    void sumOverPartition() {
        List<String> rows = connection
                .execute("SELECT k, sum(n) OVER (PARTITION BY k) FROM (VALUES ('a',1),('a',2),('b',5)) t(k,n) "
                        + "ORDER BY k, n")
                .map(row -> row.getString(1) + "=" + row.getLong(2));
        assertEquals(List.of("a=3", "a=3", "b=5"), rows);
    }

    @Test
    void filterClause() {
        assumeServerAtLeast("aggregate FILTER clause", 9, 4);
        try (PgResultStream rs =
                connection.execute("SELECT count(*) FILTER (WHERE g % 2 = 0) FROM generate_series(1,10) g")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(5L, rs.currentRow().getLong(1));
        }
    }

    @Test
    void distinctAggregate() {
        try (PgResultStream rs =
                connection.execute("SELECT count(DISTINCT v) FROM (VALUES (1),(1),(2),(3),(3)) t(v)")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(3L, rs.currentRow().getLong(1));
        }
    }
}
