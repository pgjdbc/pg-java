package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class InsertMultiValuesRewriterTest {

    private final InsertMultiValuesRewriter rewriter = new InsertMultiValuesRewriter();

    private void assertRewrites(String sql, int paramCount, String expectedPrefix, int[] expectedSources) {
        Optional<ValuesTemplate> result = rewriter.rewrite(sql, paramCount);
        assertTrue(result.isPresent(), () -> "expected a rewrite for: " + sql);
        ValuesTemplate t = result.get();
        assertEquals(expectedPrefix, t.prefix(), sql);
        assertArrayEquals(expectedSources, t.tupleParameterSources(), sql);
        assertEquals("", t.suffix(), sql);
        assertEquals(CountSemantics.ONE_PER_ELEMENT, t.countSemantics(), sql);
    }

    private void assertDeclines(String sql, int paramCount) {
        assertTrue(rewriter.rewrite(sql, paramCount).isEmpty(), () -> "expected no rewrite for: " + sql);
    }

    @Test
    void idIsTheStableVersionedIdentifier() {
        assertEquals("builtin/insert-values@1", rewriter.id());
        assertEquals(InsertMultiValuesRewriter.ID, rewriter.id());
    }

    @Test
    void rewritesTheBasicMultiColumnInsert() {
        assertRewrites(
                "INSERT INTO t (a, b, c) VALUES (?, ?, ?)", 3, "INSERT INTO t (a, b, c) VALUES", new int[] {0, 1, 2});
    }

    @Test
    void rewritesASingleColumnInsert() {
        assertRewrites("INSERT INTO t (a) VALUES (?)", 1, "INSERT INTO t (a) VALUES", new int[] {0});
    }

    @Test
    void keywordsAreCaseInsensitive() {
        assertRewrites("insert Into t (a, b) values (?, ?)", 2, "INSERT INTO t (a, b) VALUES", new int[] {0, 1});
    }

    @Test
    void preservesSchemaQualifiedTable() {
        assertRewrites("INSERT INTO s.t (a, b) VALUES (?, ?)", 2, "INSERT INTO s.t (a, b) VALUES", new int[] {0, 1});
    }

    @Test
    void preservesQuotedIdentifiers() {
        assertRewrites(
                "INSERT INTO \"T\" (\"a\", \"b\") VALUES (?, ?)",
                2,
                "INSERT INTO \"T\" (\"a\", \"b\") VALUES",
                new int[] {0, 1});
    }

    @Test
    void declinesWithoutAnExplicitColumnList() {
        assertDeclines("INSERT INTO t VALUES (?, ?)", 2);
    }

    @Test
    void declinesOnNonPlaceholderValuesItems() {
        assertDeclines("INSERT INTO t (a, b) VALUES (?, now())", 1);
        assertDeclines("INSERT INTO t (a, b) VALUES (?, 1)", 1);
        assertDeclines("INSERT INTO t (a, b) VALUES (?, DEFAULT)", 1);
        assertDeclines("INSERT INTO t (a) VALUES (?::int)", 1); // a cast is not a bare placeholder
    }

    @Test
    void declinesOnMultipleValuesRows() {
        assertDeclines("INSERT INTO t (a) VALUES (?), (?)", 2);
    }

    @Test
    void declinesOnReturningAndOnConflict() {
        assertDeclines("INSERT INTO t (a) VALUES (?) RETURNING id", 1);
        assertDeclines("INSERT INTO t (a) VALUES (?) ON CONFLICT DO NOTHING", 1);
    }

    @Test
    void declinesWhenPlaceholderCountDoesNotMatchColumns() {
        assertDeclines("INSERT INTO t (a, b) VALUES (?)", 1);
        assertDeclines("INSERT INTO t (a) VALUES (?, ?)", 2);
    }

    @Test
    void declinesWhenParameterCountDisagreesWithPlaceholders() {
        // The batch's per-row parameter count must match the placeholders the SQL carries.
        assertDeclines("INSERT INTO t (a, b) VALUES (?, ?)", 3);
    }

    @Test
    void declinesOnNonInsertOrMalformedInput() {
        assertDeclines("UPDATE t SET a = ? WHERE id = ?", 2);
        assertDeclines("SELECT ?", 1);
        assertDeclines("INSERT INTO t (a) VALUES (?) ; DROP TABLE t", 1);
        assertDeclines(null, 1);
        assertDeclines("INSERT INTO t (a) VALUES (?)", 0);
    }
}
