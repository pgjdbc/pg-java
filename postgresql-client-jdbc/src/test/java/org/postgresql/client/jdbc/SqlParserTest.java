package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        assertEquals("select coalesce($1,$2)", p.nativeSql());
        assertEquals(2, p.parameterCount());
    }

    @Test
    void translatesDayofmonthToBalancedExtract() {
        assertEquals(
                "select extract(day from d)", parse("select {fn dayofmonth(d)}").nativeSql());
        // Placeholders inside the argument still become $n.
        ParsedSql p = parse("select {fn dayofmonth(?)}");
        assertEquals("select extract(day from $1)", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void translatesLocateWithInKeyword() {
        assertEquals(
                "select position('a' in 'abc')",
                parse("select {fn locate('a', 'abc')}").nativeSql());
    }

    @Test
    void translatesThreeArgLocateWithOffset() {
        assertEquals(
                "select (position('a' in substring('abc' from 2))*sign(position('a' in substring('abc' from 2)))+2-1)",
                parse("select {fn locate('a', 'abc', 2)}").nativeSql());
    }

    @Test
    void translatesUserWithoutParentheses() {
        // pgjdbc spells it "user" (equivalent to current_user); ported code asserts on nativeSQL.
        assertEquals("select user", parse("select {fn user()}").nativeSql());
    }

    @Test
    void translatesTimestampAddToIntervalArithmetic() {
        // Spelled exactly as pgjdbc does (pgjdbc-suite ReplaceProcessingTest asserts on nativeSQL).
        assertEquals(
                "select (CAST( $1||' year' as interval)+ now())",
                parse("select {fn timestampadd(SQL_TSI_YEAR, ?, {fn now()})}").nativeSql());
        assertEquals(
                "select (CAST( 5||' hour' as interval)+ t)",
                parse("select {fn timestampadd(SQL_TSI_HOUR, 5, t)}").nativeSql());
        // Unsupported unit or arity passes through untranslated, as before.
        assertEquals(
                "select timestampadd(SQL_TSI_QUARTER, 1, t)",
                parse("select {fn timestampadd(SQL_TSI_QUARTER, 1, t)}").nativeSql());
    }

    @Test
    void translatesDatabaseAsFunctionCall() {
        assertEquals(
                "select current_database()", parse("select {fn database()}").nativeSql());
    }

    @Test
    void locateArgumentsKeepEmbeddedCommas() {
        // A comma inside a nested call or string must not split the argument list.
        assertEquals(
                "select position(foo(a, b) in s)",
                parse("select {fn locate(foo(a, b), s)}").nativeSql());
        assertEquals(
                "select position(',' in s)", parse("select {fn locate(',', s)}").nativeSql());
    }

    @Test
    void unknownFnPassesThrough() {
        assertEquals("select my_func(a, b)", parse("select {fn my_func(a, b)}").nativeSql());
    }

    @Test
    void expandsCallEscape() {
        ParsedSql p = parse("{call my_proc(?)}");
        assertEquals("SELECT * FROM my_proc($1)", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void expandsReturnValueCallEscapeWithSpaces() {
        assertEquals("SELECT * FROM f($1)", parse("{? = call f(?)}").nativeSql());
        assertEquals("SELECT * FROM f($1)", parse("{?= call f(?)}").nativeSql());
        assertEquals("SELECT * FROM f($1)", parse("{?=call f(?)}").nativeSql());
    }

    @Test
    void rejectsUnknownEscapeClause() {
        // The JDBC boundary maps this distinct unchecked type to a SQLSyntaxErrorException (F8); it
        // still extends IllegalArgumentException for callers that only catch the parser contract.
        assertThrows(UnsupportedEscapeException.class, () -> parse("select {bogus 5}"));
        assertThrows(UnsupportedEscapeException.class, () -> parse("select {limit 5}"));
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
        assertEquals("select coalesce(a,b) where x = ?", p.nativeSql());
        assertEquals(0, p.parameterCount());
    }

    @Test
    void detectsMultipleStatements() {
        assertTrue(parse("select 1; select 2").multiStatement());
        assertFalse(parse("select 1;").multiStatement());
        assertFalse(parse("select ';'").multiStatement());
        assertFalse(parse("select 1; -- trailing comment\n").multiStatement());
    }

    @Test
    void fnArgumentsStepOverDollarQuotesEStringsAndComments() {
        // Commas and parentheses inside these are not syntax; splitting there mistranslated the call.
        assertEquals(
                "coalesce($$a,b)$$,'x')",
                SqlParser.parse("{fn ifnull($$a,b)$$,'x')}", true).nativeSql());
        assertEquals(
                "coalesce(E'it\\'s, ok','x')",
                SqlParser.parse("{fn ifnull(E'it\\'s, ok','x')}", true).nativeSql());
        assertEquals(
                "position('a' in b /* , ) */)",
                SqlParser.parse("{fn locate('a', b /* , ) */)}", true).nativeSql());
    }

    @Test
    void dollarInsideAnIdentifierDoesNotMakeAnEString() {
        // x$e is one identifier, so the quote after it opens a plain string, in which a backslash
        // is an ordinary character and the next quote closes it.
        ParsedSql p = SqlParser.parse("select x$e'\\', ?", false);
        assertEquals("select x$e'\\', $1", p.nativeSql());
        assertEquals(1, p.parameterCount());
    }

    @Test
    void aCommentInAnEscapeArgumentKeepsItsNewline() {
        // Without the newline the comment would run over 'l1 and leave l2 outside a literal.
        ParsedSql p = parse("SELECT {fn ifnull(a -- c\n, 'x')}, 'l1\nl2'");
        assertEquals("SELECT coalesce(a -- c\n,'x'), 'l1\nl2'", p.nativeSql());
        ParsedSql q = parse("SELECT {fn locate('a', b -- c\n)}");
        assertEquals("SELECT position('a' in b -- c\n)", q.nativeSql());
    }

    @Test
    void aContinuedEscapeStringKeepsItsEscapes() {
        // The backend reads a' , ? -- as one E'' string, so there is no placeholder.
        ParsedSql p = parse("SELECT E'a'\n'\\' , ? -- '");
        assertEquals(0, p.parameterCount());
        ParsedSql q = parse("SELECT 'a' -- c\n'b', ?");
        assertEquals("SELECT 'a' -- c\n'b', $1", q.nativeSql());
        ParsedSql r = parse("SELECT 'a' 'b', ?");
        assertEquals(1, r.parameterCount());
    }

    @Test
    void aDollarInsideAnIdentifierDoesNotOpenAQuote() {
        ParsedSql p = parse("SELECT x$b$ , $b$ ? $b$");
        assertEquals("SELECT x$b$ , $b$ ? $b$", p.nativeSql());
        assertEquals(0, p.parameterCount());
        ParsedSql q = parse("SELECT ?, $1$a$ ? $a$");
        assertEquals(1, q.parameterCount());
    }

    @Test
    void anEAfterANonAsciiCharacterIsPartOfAnIdentifier() {
        ParsedSql p = parse("SELECT \u00A7e'\\' ? '  ?  '");
        assertEquals("SELECT \u00A7e'\\' $1 '  ?  '", p.nativeSql());
    }

    @Test
    void anUnpairedSurrogateDoesNotFormADollarTag() {
        ParsedSql p = parse("SELECT $a\uD800$ ? $a\uD800$, ?");
        assertEquals(2, p.parameterCount());
        ParsedSql q = parse("SELECT $a\uD83D\uDE00$ ? $a\uD83D\uDE00$, ?");
        assertEquals(1, q.parameterCount());
    }

    @Test
    void containsKeywordSkipsIdentifiersThatEndInTheKeyword() {
        assertFalse(SqlParser.containsKeyword("insert into t (x$returning) values (1)", "returning"));
        assertFalse(SqlParser.containsKeyword("insert into t (\u00e9returning) values (1)", "returning"));
        assertTrue(SqlParser.containsKeyword("insert into t values (1) returning id", "returning"));
    }
}
