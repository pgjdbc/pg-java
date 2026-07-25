package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.ResultSummary;

/**
 * Exercises standalone VALUES lists, the set operators (UNION/UNION ALL/INTERSECT/EXCEPT), and
 * multi-row INSERT against a real PostgreSQL, checking that the cursor adapters
 * ({@code map}/{@code count}) and the {@code CommandComplete} summary report the expected shapes
 * for relation-producing statements that are not simple single-table SELECTs (ADR-0003).
 */
@Timeout(60)
class ValuesAndSetOpsIT extends AbstractPostgresIT {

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
    void valuesList() {
        List<Integer> firstColumn =
                connection.execute("VALUES (1,'a'),(2,'b'),(3,'c')").map(row -> row.getInt(1));
        assertEquals(List.of(1, 2, 3), firstColumn);

        try (PgResultStream rs = connection.execute("VALUES (1,'a'),(2,'b'),(3,'c')")) {
            assertTrue(rs.next(), "expected at least one row");
            assertEquals("a", rs.currentRow().getString(2));
        }
    }

    @Test
    void unionDistinctAndAll() {
        assertEquals(
                2L, connection.execute("SELECT 1 UNION SELECT 1 UNION SELECT 2").count());
        assertEquals(2L, connection.execute("SELECT 1 UNION ALL SELECT 1").count());
    }

    @Test
    void intersect() {
        List<Integer> values = connection
                .execute("SELECT generate_series(1,5) INTERSECT SELECT generate_series(3,8)")
                .map(row -> row.getInt(1));
        List<Integer> sorted = new ArrayList<>(values);
        sorted.sort(null);
        assertEquals(List.of(3, 4, 5), sorted);
    }

    @Test
    void except() {
        List<Integer> values = connection
                .execute("SELECT generate_series(1,5) EXCEPT SELECT generate_series(3,8)")
                .map(row -> row.getInt(1));
        List<Integer> sorted = new ArrayList<>(values);
        sorted.sort(null);
        assertEquals(List.of(1, 2), sorted);
    }

    @Test
    void multiRowInsertCountsRows() {
        try (PgResultStream rs = connection.execute("CREATE TEMP TABLE t(id int, v text)")) {
            while (rs.next()) {
                // drain the DDL result
            }
        }

        try (PgResultStream rs = connection.execute("INSERT INTO t VALUES (1,'a'),(2,'b'),(3,'c'),(4,'d')")) {
            while (rs.next()) {
                // drain so CommandComplete is consumed before summary()
            }
            ResultSummary summary = rs.summary();
            assertTrue(summary.affectedRows().isPresent());
            assertEquals(4L, summary.affectedRows().getAsLong());
        }

        assertEquals(4L, selectCount("SELECT count(*) FROM t"));
    }

    /** Reads a single-row {@code count(*)} result as a long. */
    private static long selectCount(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void valuesWithParameters() {
        List<Integer> values = connection
                .execute("VALUES ($1::int4),($2::int4)", List.<Object>of(10, 20))
                .map(row -> row.getInt(1));
        assertEquals(2, values.size());
        int sum = 0;
        for (int value : values) {
            sum += value;
        }
        assertEquals(30, sum);
    }

    @Test
    void orderByLimitOffset() {
        List<Integer> values = connection
                .execute("SELECT g FROM generate_series(1,100) g ORDER BY g DESC LIMIT 5 OFFSET 2")
                .map(row -> row.getInt(1));
        assertEquals(5, values.size());
        assertEquals(98, values.get(0));
    }
}
