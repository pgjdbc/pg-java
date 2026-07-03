package com.jackdb.pgjava.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class InsertArrayRewriterTest {

    private final InsertArrayRewriter rewriter = new InsertArrayRewriter();

    private void assertRewrites(String sql, int paramCount, String expectedSql, int[] expectedSources) {
        Optional<RewriteResult> result = rewriter.rewrite(sql, paramCount);
        assertTrue(result.isPresent(), () -> "expected a rewrite for: " + sql);
        RewriteResult r = result.get();
        assertEquals(expectedSql, r.sql(), sql);
        assertArrayEquals(expectedSources, r.arrayParameterSources(), sql);
        assertEquals(CountSemantics.ONE_PER_ELEMENT, r.countSemantics(), sql);
    }

    private void assertDeclines(String sql, int paramCount) {
        assertTrue(rewriter.rewrite(sql, paramCount).isEmpty(), () -> "expected no rewrite for: " + sql);
    }

    @Test
    void idIsTheStableVersionedIdentifier() {
        assertEquals("builtin/insert@1", rewriter.id());
        assertEquals(InsertArrayRewriter.ID, rewriter.id());
    }

    @Test
    void rewritesTheBasicMultiColumnInsert() {
        assertRewrites(
                "INSERT INTO t (a, b, c) VALUES (?, ?, ?)",
                3,
                "INSERT INTO t (a, b, c) SELECT * FROM unnest(?, ?, ?)",
                new int[] {0, 1, 2});
    }

    @Test
    void rewritesASingleColumnInsert() {
        assertRewrites("INSERT INTO t (a) VALUES (?)", 1, "INSERT INTO t (a) SELECT * FROM unnest(?)", new int[] {0});
    }

    @Test
    void keywordsAreCaseInsensitive() {
        assertRewrites(
                "insert Into t (a, b) values (?, ?)",
                2,
                "INSERT INTO t (a, b) SELECT * FROM unnest(?, ?)",
                new int[] {0, 1});
    }

    @Test
    void preservesSchemaQualifiedTable() {
        assertRewrites(
                "INSERT INTO s.t (a, b) VALUES (?, ?)",
                2,
                "INSERT INTO s.t (a, b) SELECT * FROM unnest(?, ?)",
                new int[] {0, 1});
    }

    @Test
    void preservesQuotedIdentifiers() {
        assertRewrites(
                "INSERT INTO \"S\".\"T\" (\"A B\") VALUES (?)",
                1,
                "INSERT INTO \"S\".\"T\" (\"A B\") SELECT * FROM unnest(?)",
                new int[] {0});
    }

    @Test
    void toleratesCommentsAndOddWhitespace() {
        // Only the table reference and column-list text are reproduced verbatim (the column list keeps
        // its inner comment); all other spacing/comments collapse to the canonical single-space form.
        assertRewrites(
                "-- load\nINSERT /*x*/ INTO   t\n (a /*c*/, b)  VALUES\t(?, ?)",
                2,
                "INSERT INTO t (a /*c*/, b) SELECT * FROM unnest(?, ?)",
                new int[] {0, 1});
    }

    @Test
    void dropsAnOptionalTrailingSemicolon() {
        assertRewrites("INSERT INTO t (a) VALUES (?);", 1, "INSERT INTO t (a) SELECT * FROM unnest(?)", new int[] {0});
    }

    @Test
    void declinesInsertWithoutAnExplicitColumnList() {
        assertDeclines("INSERT INTO t VALUES (?, ?)", 2);
    }

    @Test
    void declinesReturning() {
        assertDeclines("INSERT INTO t (a) VALUES (?) RETURNING id", 1);
    }

    @Test
    void declinesOnConflict() {
        assertDeclines("INSERT INTO t (a) VALUES (?) ON CONFLICT DO NOTHING", 1);
    }

    @Test
    void declinesMultiRowValues() {
        assertDeclines("INSERT INTO t (a) VALUES (?), (?)", 2);
    }

    @Test
    void declinesNonPlaceholderValuesItems() {
        assertDeclines("INSERT INTO t (a, b) VALUES (?, 1)", 1); // literal
        assertDeclines("INSERT INTO t (a, b) VALUES (?, DEFAULT)", 1); // DEFAULT
        assertDeclines("INSERT INTO t (a) VALUES (? + 1)", 1); // expression
        assertDeclines("INSERT INTO t (a) VALUES (?::int)", 1); // cast
        assertDeclines("INSERT INTO t (a, b) VALUES (?, 'x?y')", 1); // string literal (the ? inside is not a param)
    }

    @Test
    void declinesCteWrappedInsert() {
        assertDeclines("WITH x AS (SELECT 1) INSERT INTO t (a) VALUES (?)", 1);
    }

    @Test
    void declinesInsertSelect() {
        assertDeclines("INSERT INTO t (a) SELECT ?", 1);
    }

    @Test
    void declinesAsAlias() {
        assertDeclines("INSERT INTO t AS x (a) VALUES (?)", 1);
    }

    @Test
    void declinesTrailingStatement() {
        assertDeclines("INSERT INTO t (a) VALUES (?); SELECT 1", 1);
    }

    @Test
    void declinesNonInsert() {
        assertDeclines("UPDATE t SET a = ? WHERE id = ?", 2);
        assertDeclines("DELETE FROM t WHERE id = ?", 1);
    }

    @Test
    void declinesWhenColumnAndPlaceholderCountsDiffer() {
        assertDeclines("INSERT INTO t (a, b) VALUES (?)", 1); // 2 columns, 1 placeholder
    }

    @Test
    void declinesWhenParameterCountDoesNotMatchPlaceholders() {
        // The caller-reported parameter count must equal the recognized placeholder count.
        assertDeclines("INSERT INTO t (a) VALUES (?)", 2);
    }

    @Test
    void declinesOnUnterminatedConstructs() {
        assertDeclines("INSERT INTO t (a) VALUES (?) /* unterminated", 1);
        assertDeclines("INSERT INTO t (a, b) VALUES (?, 'unterminated", 1);
    }

    @Test
    void rewritesDespiteATrailingLineComment() {
        // A trailing line comment is insignificant; the statement is still complete.
        assertRewrites(
                "INSERT INTO t (a) VALUES (?) -- trailing note",
                1,
                "INSERT INTO t (a) SELECT * FROM unnest(?)",
                new int[] {0});
    }

    @Test
    void declinesNullSqlAndNonPositiveParameterCount() {
        assertDeclines(null, 1);
        assertDeclines("INSERT INTO t (a) VALUES (?)", 0);
    }
}
