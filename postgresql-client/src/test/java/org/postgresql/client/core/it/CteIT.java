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
 * Exercises Common Table Expressions against a real PostgreSQL: plain WITH, WITH RECURSIVE,
 * multiple CTEs in one statement, data-modifying CTEs (DELETE ... RETURNING feeding an INSERT),
 * and a parameterized CTE. A single connection is shared across the class (ADR-0003).
 */
@Timeout(60)
class CteIT extends AbstractPostgresIT {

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

    /** Runs a statement that returns no usable rows (DDL/DML), draining it to release the connection. */
    private static void exec(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            rs.count();
        }
    }

    @Test
    void simpleCte() {
        try (PgResultStream rs =
                connection.execute("WITH t AS (SELECT 1 AS x UNION ALL SELECT 2) SELECT sum(x) FROM t")) {
            assertTrue(rs.next());
            assertEquals(3L, rs.currentRow().getLong(1));
        }
    }

    @Test
    void recursiveCteCountsToN() {
        try (PgResultStream rs =
                connection.execute("WITH RECURSIVE c(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c WHERE n < 10)"
                        + " SELECT count(*), max(n) FROM c")) {
            assertTrue(rs.next());
            assertEquals(10L, rs.currentRow().getLong(1));
            assertEquals(10, rs.currentRow().getInt(2));
        }
    }

    @Test
    void recursiveCteReturnsSequence() {
        try (PgResultStream rs =
                connection.execute("WITH RECURSIVE c(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c WHERE n < 10)"
                        + " SELECT n FROM c ORDER BY n")) {
            List<Integer> values = rs.map(row -> row.getInt(1));
            assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), values);
        }
    }

    @Test
    void multipleCtes() {
        try (PgResultStream rs =
                connection.execute("WITH a AS (SELECT 1 AS x), b AS (SELECT 2 AS y) SELECT a.x + b.y FROM a, b")) {
            assertTrue(rs.next());
            assertEquals(3, rs.currentRow().getInt(1));
        }
    }

    @Test
    void dataModifyingCte() {
        exec("DROP TABLE IF EXISTS src");
        exec("DROP TABLE IF EXISTS dst");
        exec("CREATE TEMP TABLE src(id int)");
        exec("CREATE TEMP TABLE dst(id int)");
        exec("INSERT INTO src(id) VALUES (1), (2), (3)");
        try {
            exec("WITH d AS (DELETE FROM src RETURNING id) INSERT INTO dst SELECT id FROM d");

            try (PgResultStream rs = connection.execute("SELECT count(*) FROM src")) {
                assertTrue(rs.next());
                assertEquals(0L, rs.currentRow().getLong(1));
            }
            try (PgResultStream rs = connection.execute("SELECT count(*) FROM dst")) {
                assertTrue(rs.next());
                assertEquals(3L, rs.currentRow().getLong(1));
            }
        } finally {
            exec("DROP TABLE IF EXISTS src");
            exec("DROP TABLE IF EXISTS dst");
        }
    }

    @Test
    void cteWithParameter() {
        try (PgResultStream rs = connection.execute(
                "WITH t AS (SELECT generate_series(1, $1) AS n) SELECT count(*) FROM t", List.<Object>of(7))) {
            assertTrue(rs.next());
            assertEquals(7L, rs.currentRow().getLong(1));
        }
    }
}
