package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Tests for the generated-keys {@code RETURNING} rewriting (N3.7): it must produce valid SQL for
 * trailing terminators and data-modifying CTEs, and leave non-DML and already-returning SQL alone.
 */
class PgGeneratedKeysRewriteTest {

    @Test
    void appendsReturningStarToPlainInsert() {
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING *", PgStatement.appendReturning("INSERT INTO t VALUES (1)", null));
    }

    @Test
    void insertsReturningBeforeTrailingSemicolon() {
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING *;",
                PgStatement.appendReturning("INSERT INTO t VALUES (1);", null));
    }

    @Test
    void handlesTrailingWhitespaceAfterSemicolon() {
        String rewritten = PgStatement.appendReturning("UPDATE t SET a = 1 ;  ", null);
        assertTrue(rewritten.contains("RETURNING *"), rewritten);
        assertTrue(rewritten.trim().endsWith(";"), rewritten); // the terminator is preserved after RETURNING
    }

    @Test
    void quotesExplicitKeyColumns() {
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING \"id\", \"created_at\"",
                PgStatement.appendReturning("INSERT INTO t VALUES (1)", new String[] {"id", "created_at"}));
    }

    @Test
    void escapesDoubleQuotesInKeyColumns() {
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING \"we\"\"ird\"",
                PgStatement.appendReturning("INSERT INTO t VALUES (1)", new String[] {"we\"ird"}));
    }

    @Test
    void leavesExistingReturningAlone() {
        String sql = "INSERT INTO t VALUES (1) RETURNING id";
        assertEquals(sql, PgStatement.appendReturning(sql, null));
    }

    @Test
    void leavesPlainSelectAlone() {
        assertEquals("SELECT 1", PgStatement.appendReturning("SELECT 1", null));
    }

    @Test
    void leavesDataQueryingWithAlone() {
        String sql = "WITH x AS (SELECT 1) SELECT * FROM x";
        assertEquals(sql, PgStatement.appendReturning(sql, null));
    }

    @Test
    void appendsReturningToDataModifyingWith() {
        assertEquals(
                "WITH x AS (SELECT 1) INSERT INTO t SELECT * FROM x RETURNING *",
                PgStatement.appendReturning("WITH x AS (SELECT 1) INSERT INTO t SELECT * FROM x", null));
    }

    @Test
    void leavesReturningInsideStringLiteralAlone() {
        // The word "returning" lives in a literal, so a real RETURNING clause must still be appended.
        String sql = "INSERT INTO t(msg) VALUES ('use returning here')";
        assertEquals(
                "INSERT INTO t(msg) VALUES ('use returning here') RETURNING *", PgStatement.appendReturning(sql, null));
        assertFalse(PgStatement.hasReturning(sql));
    }

    @Test
    void insertsReturningBeforeTrailingLineComment() {
        // The RETURNING must land before the "-- c" comment, not inside it where the server ignores it.
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING * -- c",
                PgStatement.appendReturning("INSERT INTO t VALUES (1) -- c", null));
    }

    @Test
    void insertsReturningBeforeTrailingBlockComment() {
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING * /* c */",
                PgStatement.appendReturning("INSERT INTO t VALUES (1) /* c */", null));
    }

    @Test
    void insertsReturningBeforeSemicolonThenComment() {
        assertEquals(
                "INSERT INTO t VALUES (1) RETURNING *; -- c",
                PgStatement.appendReturning("INSERT INTO t VALUES (1); -- c", null));
    }

    @Test
    void detectsDmlAfterLeadingBlockComment() {
        assertEquals(
                "/* hint */ INSERT INTO t VALUES (1) RETURNING *",
                PgStatement.appendReturning("/* hint */ INSERT INTO t VALUES (1)", null));
    }

    @Test
    void leavesDataQueryingWithAloneDespiteDmlKeywordInComment() {
        // "delete" appears only inside a comment; this is a read-only CTE and must not get RETURNING.
        String sql = "WITH x AS (SELECT 1) SELECT * FROM x /* delete */";
        assertEquals(sql, PgStatement.appendReturning(sql, null));
    }
}
