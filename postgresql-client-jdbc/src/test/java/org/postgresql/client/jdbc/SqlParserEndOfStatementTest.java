package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * {@link SqlParser#endOfFirstStatement} locates the splice point for a trailing clause (RETURNING):
 * just past the last significant token, before any trailing comment or top-level {@code ;}, and not
 * fooled by a {@code ;} or {@code --} inside a string/quoted/dollar body (N1.12 F2).
 */
class SqlParserEndOfStatementTest {

    private static String splice(String sql) {
        // Mimics appendReturning's splice so the boundary is easy to read in the assertions.
        int end = SqlParser.endOfFirstStatement(sql);
        return sql.substring(0, end) + "|" + sql.substring(end);
    }

    @Test
    void endOfPlainStatementIsEnd() {
        assertEquals("INSERT INTO t VALUES (1)|", splice("INSERT INTO t VALUES (1)"));
    }

    @Test
    void splicesBeforeTrailingSemicolon() {
        assertEquals("INSERT INTO t VALUES (1)|;", splice("INSERT INTO t VALUES (1);"));
    }

    @Test
    void splicesBeforeTrailingLineComment() {
        assertEquals("INSERT INTO t VALUES (1)| -- c", splice("INSERT INTO t VALUES (1) -- c"));
    }

    @Test
    void splicesBeforeTrailingBlockComment() {
        assertEquals("INSERT INTO t VALUES (1)| /* c */", splice("INSERT INTO t VALUES (1) /* c */"));
    }

    @Test
    void splicesBeforeSemicolonThenComment() {
        assertEquals("INSERT INTO t VALUES (1)|; -- c", splice("INSERT INTO t VALUES (1); -- c"));
    }

    @Test
    void ignoresSemicolonInsideStringLiteral() {
        assertEquals("INSERT INTO t VALUES ('a;b')|", splice("INSERT INTO t VALUES ('a;b')"));
    }

    @Test
    void ignoresCommentMarkersInsideStringLiteral() {
        assertEquals("INSERT INTO t VALUES ('a -- b')|", splice("INSERT INTO t VALUES ('a -- b')"));
    }

    @Test
    void stopsAtFirstTopLevelSemicolon() {
        assertEquals("INSERT INTO t VALUES (1)|; SELECT 2", splice("INSERT INTO t VALUES (1); SELECT 2"));
    }
}
