package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SqlParserTest {

    private static ParsedSql parse(String sql) {
        return SqlParser.parse(sql, true);
    }

    @Test
    void rewritesPlaceholders() {
        ParsedSql p = parse("select * from t where a = ? and b = ?");
        assertEquals("select * from t where a = $1 and b = $2", p.nativeSql());
        assertEquals(2, p.parameterCount());
        assertFalse(p.multiStatement());
    }

    @Test
    void skipsPlaceholdersInStringLiterals() {
        ParsedSql p = parse("select '?' , ? , 'a''?b'");
        assertEquals("select '?' , $1 , 'a''?b'", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void skipsPlaceholdersInQuotedIdentifiers() {
        ParsedSql p = parse("select \"c?\" from t where x = ?");
        assertEquals("select \"c?\" from t where x = $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void skipsPlaceholdersInComments() {
        ParsedSql p = parse("select ? -- a ? here\n, ? /* and ? */, ?");
        assertEquals("select $1 -- a ? here\n, $2 /* and ? */, $3", p.nativeSql());
        assertEquals(3, p.parameterCount());
    }

    @Test
    void handlesNestedBlockComments() {
        ParsedSql p = parse("select /* a /* ? */ b */ ?");
        assertEquals("select /* a /* ? */ b */ $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void skipsPlaceholdersInDollarQuotes() {
        ParsedSql p = parse("select $$ ? $$, $tag$ ? $tag$, ?");
        assertEquals("select $$ ? $$, $tag$ ? $tag$, $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void collapsesDoubledQuestionMarkOperators() {
        ParsedSql p = parse("select data ??| array['a'] from t where id = ?");
        assertEquals("select data ?| array['a'] from t where id = $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void escapeStringAllowsBackslashEscapedQuote() {
        ParsedSql p = parse("select E'a\\'?b', ?");
        assertEquals("select E'a\\'?b', $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void preservesCast() {
        ParsedSql p = parse("select ?::uuid");
        assertEquals("select $1::uuid", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void expandsDateTimeEscapes() {
        assertEquals("DATE '2020-01-01'", parse("{d '2020-01-01'}").nativeSql());
        assertEquals("TIME '12:00:00'", parse("{t '12:00:00'}").nativeSql());
        assertEquals(
                "TIMESTAMP '2020-01-01 12:00:00'",
                parse("{ts '2020-01-01 12:00:00'}").nativeSql());
    }

    @Test
    void expandsFnEscapeWithParameters() {
        ParsedSql p = parse("select {fn ifnull(?, ?)}");
        assertEquals("select coalesce($1, $2)", p.nativeSql());
        assertEquals(2, p.parameterCount());
    }

    @Test
    void expandsCallEscape() {
        ParsedSql p = parse("{call my_proc(?)}");
        assertEquals("SELECT * FROM my_proc($1)", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void escapeProcessingDisabledLeavesBracesAlone() {
        ParsedSql p = SqlParser.parse("select {d '2020-01-01'}, ?", false);
        assertEquals("select {d '2020-01-01'}, $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void statementModeLeavesQuestionMarksAlone() {
        ParsedSql p = SqlParser.parse("select {fn ifnull(a, b)} where x = ?", true, false);
        assertEquals("select coalesce(a, b) where x = ?", p.nativeSql());
        assertEquals(0, p.parameterCount());
    }

    @Test
    void detectsMultipleStatements() {
        assertTrue(parse("select 1; select 2").multiStatement());
        assertFalse(parse("select 1;").multiStatement());
        assertFalse(parse("select ';'").multiStatement());
        assertFalse(parse("select 1; -- trailing comment\n").multiStatement());
    }
}
