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
import org.postgresql.client.core.ResultSummary;

/**
 * Checks the {@link ResultSummary} command tag and affected-row counts that PostgreSQL reports
 * via {@code CommandComplete} for the main statement kinds (SELECT, INSERT, UPDATE, DELETE, DDL)
 * against a real server (ADR-0003). The stream is always drained before {@code summary()} is read,
 * since the tag arrives only after the rows.
 */
@Timeout(60)
class ResultSummaryIT extends AbstractPostgresIT {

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

    /** Executes {@code sql}, drains every row so the command tag is available, then returns the summary. */
    private static ResultSummary runAndSummarize(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            while (rs.next()) {
                // drain so CommandComplete is consumed before summary()
            }
            return rs.summary();
        }
    }

    @Test
    void selectSummary() {
        ResultSummary s = runAndSummarize("SELECT * FROM (VALUES (1),(2),(3)) v(x)");
        assertEquals("SELECT", s.command());
        assertTrue(s.affectedRows().isPresent());
        assertEquals(3L, s.affectedRows().getAsLong());
    }

    @Test
    void insertSummary() {
        runAndSummarize("CREATE TEMP TABLE rs_insert(id int)");
        ResultSummary s = runAndSummarize("INSERT INTO rs_insert VALUES (1),(2)");
        assertEquals("INSERT", s.command());
        assertTrue(s.affectedRows().isPresent());
        assertEquals(2L, s.affectedRows().getAsLong());
    }

    @Test
    void updateSummary() {
        runAndSummarize("CREATE TEMP TABLE rs_update(id int)");
        runAndSummarize("INSERT INTO rs_update VALUES (1),(2),(3)");
        ResultSummary s = runAndSummarize("UPDATE rs_update SET id = id + 1");
        assertEquals("UPDATE", s.command());
        assertTrue(s.affectedRows().isPresent());
        assertEquals(3L, s.affectedRows().getAsLong());
    }

    @Test
    void deleteSummary() {
        runAndSummarize("CREATE TEMP TABLE rs_delete(id int)");
        runAndSummarize("INSERT INTO rs_delete VALUES (1),(2),(3),(4)");
        ResultSummary s = runAndSummarize("DELETE FROM rs_delete");
        assertEquals("DELETE", s.command());
        assertTrue(s.affectedRows().isPresent());
        assertEquals(4L, s.affectedRows().getAsLong());
    }

    @Test
    void ddlSummary() {
        ResultSummary s = runAndSummarize("CREATE TEMP TABLE rs_ddl(x int)");
        assertEquals("CREATE TABLE", s.command());
        assertTrue(s.affectedRows().isEmpty());
    }

    @Test
    void emptySelectSummary() {
        ResultSummary s = runAndSummarize("SELECT 1 WHERE false");
        assertEquals("SELECT", s.command());
        assertTrue(s.affectedRows().isPresent());
        assertEquals(0L, s.affectedRows().getAsLong());
    }
}
