package com.jackdb.pgjava.jdbc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Rewrites JDBC SQL into PostgreSQL-native SQL (C23.2).
 *
 * <p>A real lexer drives the rewrite so that {@code ?} placeholders are turned into {@code $n}
 * only where they are genuine parameters. It recognizes and copies through verbatim:
 * single-quoted string literals (with {@code ''} and, for {@code E'...'} strings, backslash
 * escapes), double-quoted identifiers (with {@code ""}), line ({@code --}) and block
 * ({@code /* *}{@code /}) comments (block comments nest, as in PostgreSQL), and dollar-quoted
 * strings ({@code $tag$ ... $tag$}). A literal {@code ?} (for operators such as the jsonb
 * {@code ?|}) is written {@code ??} and collapses back to a single {@code ?}.
 *
 * <p>When escape processing is enabled it also expands JDBC escape clauses: {@code {fn ...}},
 * {@code {d ...}}/{@code {t ...}}/{@code {ts ...}} date-time literals, {@code {oj ...}} outer
 * joins, {@code {escape ...}}, and {@code {call ...}} (rewritten to a {@code SELECT * FROM ...}
 * call, since PostgreSQL exposes routines as functions). Placeholders and nested escapes inside
 * a clause body are processed too.
 */
public final class SqlParser {

    private SqlParser() {}

    public static ParsedSql parse(String jdbcSql, boolean escapeProcessing) {
        return parse(jdbcSql, escapeProcessing, true);
    }

    /**
     * Rewrites {@code jdbcSql}. With {@code replacePlaceholders} false (the {@link java.sql.Statement}
     * path) a {@code ?} is left verbatim, since a plain statement has no parameters; only escape
     * clauses are expanded.
     */
    public static ParsedSql parse(String jdbcSql, boolean escapeProcessing, boolean replacePlaceholders) {
        if (jdbcSql == null) {
            throw new IllegalArgumentException("sql is null");
        }
        StringBuilder out = new StringBuilder(jdbcSql.length() + 16);
        int[] state = new int[] {0, 0}; // [paramCount, unused]
        lex(jdbcSql, 0, jdbcSql.length(), out, state, escapeProcessing, replacePlaceholders, false);
        boolean multi = hasTrailingStatement(jdbcSql);
        return new ParsedSql(out.toString(), state[0], multi);
    }

    /**
     * Lexes the region {@code [start, end)} of {@code sql} into {@code out}, rewriting parameters
     * and (when {@code escapeProcessing}) escape clauses. Returns the index where it stopped:
     * {@code end}, or the position of a top-level {@code '}'} when {@code stopAtCloseBrace} is set.
     */
    private static int lex(
            String sql,
            int start,
            int end,
            StringBuilder out,
            int[] state,
            boolean escape,
            boolean replace,
            boolean stopAtCloseBrace) {
        int i = start;
        while (i < end) {
            char c = sql.charAt(i);
            switch (c) {
                case '\'' -> i = copyString(sql, i, end, out, isEscapeStringPrefix(sql, i));
                case '"' -> i = copyDoubleQuoted(sql, i, end, out);
                case '-' -> {
                    if (i + 1 < end && sql.charAt(i + 1) == '-') {
                        i = copyLineComment(sql, i, end, out);
                    } else {
                        out.append(c);
                        i++;
                    }
                }
                case '/' -> {
                    if (i + 1 < end && sql.charAt(i + 1) == '*') {
                        i = copyBlockComment(sql, i, end, out);
                    } else {
                        out.append(c);
                        i++;
                    }
                }
                case '$' -> i = copyDollarQuote(sql, i, end, out);
                case '?' -> {
                    if (!replace) {
                        out.append('?');
                        i++;
                    } else if (i + 1 < end && sql.charAt(i + 1) == '?') {
                        out.append('?'); // ?? is an escaped literal question mark (operator use)
                        i += 2;
                    } else {
                        out.append('$').append(++state[0]);
                        i++;
                    }
                }
                case '{' -> {
                    if (escape) {
                        i = expandEscape(sql, i, end, out, state, replace);
                    } else {
                        out.append(c);
                        i++;
                    }
                }
                case '}' -> {
                    if (stopAtCloseBrace) {
                        return i;
                    }
                    out.append(c);
                    i++;
                }
                default -> {
                    out.append(c);
                    i++;
                }
            }
        }
        return end;
    }

    /** Whether the {@code '} at {@code i} opens an {@code E'...'} escape string. */
    private static boolean isEscapeStringPrefix(String sql, int i) {
        if (i == 0) {
            return false;
        }
        char prev = sql.charAt(i - 1);
        if (prev != 'e' && prev != 'E') {
            return false;
        }
        // The 'e' must be a standalone prefix, not the tail of an identifier such as "case".
        return i < 2 || !isIdentifierPart(sql.charAt(i - 2));
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** Copies a single-quoted string starting at the opening quote; returns the index past it. */
    private static int copyString(String sql, int i, int end, StringBuilder out, boolean escapeString) {
        out.append('\'');
        i++;
        while (i < end) {
            char c = sql.charAt(i);
            if (c == '\\' && escapeString && i + 1 < end) {
                out.append(c).append(sql.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '\'') {
                if (i + 1 < end && sql.charAt(i + 1) == '\'') {
                    out.append("''"); // doubled quote: an escaped quote, stay in the string
                    i += 2;
                    continue;
                }
                out.append('\'');
                return i + 1;
            }
            out.append(c);
            i++;
        }
        return end;
    }

    /** Copies a double-quoted identifier starting at the opening quote; returns the index past it. */
    private static int copyDoubleQuoted(String sql, int i, int end, StringBuilder out) {
        out.append('"');
        i++;
        while (i < end) {
            char c = sql.charAt(i);
            if (c == '"') {
                if (i + 1 < end && sql.charAt(i + 1) == '"') {
                    out.append("\"\"");
                    i += 2;
                    continue;
                }
                out.append('"');
                return i + 1;
            }
            out.append(c);
            i++;
        }
        return end;
    }

    private static int copyLineComment(String sql, int i, int end, StringBuilder out) {
        while (i < end && sql.charAt(i) != '\n') {
            out.append(sql.charAt(i));
            i++;
        }
        return i;
    }

    /** Copies a (possibly nested) block comment; returns the index past the final close. */
    private static int copyBlockComment(String sql, int i, int end, StringBuilder out) {
        int depth = 0;
        while (i < end) {
            char c = sql.charAt(i);
            if (c == '/' && i + 1 < end && sql.charAt(i + 1) == '*') {
                out.append("/*");
                depth++;
                i += 2;
            } else if (c == '*' && i + 1 < end && sql.charAt(i + 1) == '/') {
                out.append("*/");
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return end;
    }

    /**
     * Copies a dollar-quoted string ({@code $tag$ ... $tag$}) if {@code i} opens one, otherwise
     * copies the lone {@code $}. Returns the index past whatever was copied.
     */
    private static int copyDollarQuote(String sql, int i, int end, StringBuilder out) {
        int tagEnd = dollarTagEnd(sql, i, end);
        if (tagEnd < 0) {
            out.append('$');
            return i + 1;
        }
        String tag = sql.substring(i, tagEnd + 1); // includes both $ delimiters of the open tag
        int close = sql.indexOf(tag, tagEnd + 1);
        if (close < 0) {
            out.append(sql, i, end); // unterminated; copy the remainder verbatim
            return end;
        }
        int past = close + tag.length();
        out.append(sql, i, past);
        return past;
    }

    /** If {@code i} starts a dollar-quote open tag, returns the index of its closing {@code $}, else -1. */
    private static int dollarTagEnd(String sql, int i, int end) {
        int j = i + 1;
        if (j < end && sql.charAt(j) == '$') {
            return j; // empty tag $$
        }
        if (j < end && isDollarTagStart(sql.charAt(j))) {
            j++;
            while (j < end && isDollarTagPart(sql.charAt(j))) {
                j++;
            }
            if (j < end && sql.charAt(j) == '$') {
                return j;
            }
        }
        return -1;
    }

    /**
     * Whether {@code c} may start a dollar-quote tag. PostgreSQL treats the tag as an identifier,
     * whose start class is {@code [A-Za-z\200-\377_]} -- a letter, an underscore, or any non-ASCII
     * character (byte with the high bit set). Notably this admits characters such as U+203F that
     * {@link Character#isLetter} rejects, so the shared {@link #isIdentifierPart} (used by keyword
     * scanning) is deliberately not reused here.
     */
    private static boolean isDollarTagStart(char c) {
        return Character.isLetter(c) || c == '_' || c >= 0x80;
    }

    /** Whether {@code c} may continue a dollar-quote tag: a start character or an ASCII digit. */
    private static boolean isDollarTagPart(char c) {
        return isDollarTagStart(c) || (c >= '0' && c <= '9');
    }

    /**
     * Expands a JDBC escape clause beginning at the {@code '{'} at {@code i}; returns the index
     * past the matching {@code '}'}.
     */
    private static int expandEscape(String sql, int i, int end, StringBuilder out, int[] state, boolean replace) {
        int j = i + 1;
        while (j < end && Character.isWhitespace(sql.charAt(j))) {
            j++;
        }
        int wordStart = j;
        while (j < end && (Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '?' || sql.charAt(j) == '=')) {
            j++;
        }
        String keyword = sql.substring(wordStart, j).toLowerCase(Locale.ROOT);
        int bodyStart = j;
        while (bodyStart < end && Character.isWhitespace(sql.charAt(bodyStart))) {
            bodyStart++;
        }

        String prefix;
        String suffix = "";
        boolean fn = false;
        switch (keyword) {
            case "d" -> prefix = "DATE ";
            case "t" -> prefix = "TIME ";
            case "ts" -> prefix = "TIMESTAMP ";
            case "escape" -> prefix = "ESCAPE ";
            case "fn" -> {
                prefix = "";
                fn = true;
            }
            case "oj" -> prefix = "";
            case "call", "?=call", "?=" -> {
                prefix = "SELECT * FROM ";
                bodyStart = skipCallKeyword(sql, bodyStart, end);
            }
            default -> {
                if (keyword.startsWith("?")) {
                    // A stored-procedure call with a return value written with spaces, e.g.
                    // "{? = call f(...)}": the keyword reader stopped at the space after '?'.
                    prefix = "SELECT * FROM ";
                    bodyStart = skipReturnAndCall(sql, bodyStart, end);
                } else {
                    // An unrecognized escape is a client error, not something to rewrite silently.
                    // A distinct unchecked type lets the JDBC boundary raise a SQLException instead of
                    // an IllegalArgumentException (analysis-013 F8).
                    throw new UnsupportedEscapeException("unsupported JDBC escape clause: {" + keyword + " ...}");
                }
            }
        }

        StringBuilder body = new StringBuilder();
        int after = lex(sql, bodyStart, end, body, state, true, replace, true);
        out.append(prefix)
                .append(fn ? translateFn(body.toString()) : body.toString())
                .append(suffix);
        return after < end ? after + 1 : end; // consume the closing '}'
    }

    /** Skips a leading {@code =} return marker (the {@code ?} was already consumed) and the {@code call}. */
    private static int skipReturnAndCall(String sql, int i, int end) {
        int j = i;
        if (j < end && sql.charAt(j) == '=') {
            j++;
            while (j < end && Character.isWhitespace(sql.charAt(j))) {
                j++;
            }
        }
        return skipCallKeyword(sql, j, end);
    }

    /** Skips a leading {@code call} keyword (and any {@code ? =} return marker handled by the caller). */
    private static int skipCallKeyword(String sql, int i, int end) {
        int j = i;
        if (j + 4 <= end && sql.regionMatches(true, j, "call", 0, 4)) {
            j += 4;
            while (j < end && Character.isWhitespace(sql.charAt(j))) {
                j++;
            }
        }
        return j;
    }

    /**
     * Translates a {@code {fn name(args)}} body to its PostgreSQL spelling, restructuring the
     * arguments where PostgreSQL's syntax differs from the JDBC scalar function. Functions with
     * no special handling (including unknown ones, which may name a real PostgreSQL function) are
     * passed through unchanged.
     */
    private static String translateFn(String body) {
        int paren = body.indexOf('(');
        if (paren < 0) {
            return body;
        }
        String name = body.substring(0, paren).trim().toLowerCase(Locale.ROOT);
        int close = matchingParen(body, paren);
        if (close < 0) {
            return body; // unbalanced parentheses; leave the body as-is
        }
        List<String> args = splitArgs(body.substring(paren + 1, close));
        String trailing = body.substring(close + 1);
        String translated =
                switch (name) {
                    case "ifnull" -> "coalesce(" + String.join(", ", args) + ")";
                    case "user" -> "current_user"; // no-arg special form; must not carry ()
                    case "database" -> "current_database()";
                    case "dayofmonth" -> args.size() == 1 ? "extract(day from " + args.get(0) + ")" : null;
                    case "locate" -> translateLocate(args);
                    default -> null;
                };
        return translated == null ? body : translated + trailing;
    }

    /**
     * Translates JDBC {@code LOCATE(substr, str[, start])} to PostgreSQL. The two-argument form
     * maps to {@code position(substr in str)} (note the {@code in} keyword, not a comma); the
     * three-argument form searches from {@code start} and adjusts the returned index. Returns
     * {@code null} for an unsupported argument count, leaving the body untranslated.
     */
    private static String translateLocate(List<String> args) {
        if (args.size() == 2) {
            return "position(" + args.get(0) + " in " + args.get(1) + ")";
        }
        if (args.size() == 3) {
            String pos = "position(" + args.get(0) + " in substring(" + args.get(1) + " from " + args.get(2) + "))";
            return "(" + pos + "*sign(" + pos + ")+" + args.get(2) + "-1)";
        }
        return null;
    }

    /** Finds the index of the {@code ')'} matching the {@code '('} at {@code open}, or -1. */
    private static int matchingParen(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipQuoted(s, i, c);
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** Splits a function argument list on top-level commas, respecting nested parens and quotes. */
    private static List<String> splitArgs(String s) {
        List<String> args = new ArrayList<>();
        if (s.isBlank()) {
            return args;
        }
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipQuoted(s, i, c);
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                args.add(s.substring(start, i).trim());
                start = i + 1;
            }
        }
        args.add(s.substring(start).trim());
        return args;
    }

    /** Returns the index of the quote closing the one at {@code i}, treating {@code qq} as escaped. */
    private static int skipQuoted(String s, int i, char quote) {
        int j = i + 1;
        while (j < s.length()) {
            if (s.charAt(j) == quote) {
                if (j + 1 < s.length() && s.charAt(j + 1) == quote) {
                    j += 2; // doubled quote: an escaped quote, stay inside
                    continue;
                }
                return j;
            }
            j++;
        }
        return s.length() - 1; // unterminated; stop at the end (best effort)
    }

    /**
     * The first significant word in {@code sql} (lowercased) -- a run of identifier characters after
     * skipping leading whitespace and line/block comments; empty string if there is none. Used to
     * detect the leading command keyword without being fooled by a leading comment.
     */
    public static String firstKeyword(String sql) {
        int n = sql.length();
        int i = skipInsignificant(sql, 0, n);
        int start = i;
        while (i < n && isIdentifierPart(sql.charAt(i))) {
            i++;
        }
        return sql.substring(start, i).toLowerCase(Locale.ROOT);
    }

    /**
     * Whether {@code word} (case-insensitive) appears as a standalone keyword in {@code sql} outside
     * any string literal, quoted identifier, dollar-quoted string, or comment.
     */
    public static boolean containsKeyword(String sql, String word) {
        int n = sql.length();
        int len = word.length();
        int i = 0;
        StringBuilder sink = new StringBuilder();
        while (i < n) {
            char c = sql.charAt(i);
            switch (c) {
                case '\'' -> {
                    sink.setLength(0);
                    i = copyString(sql, i, n, sink, isEscapeStringPrefix(sql, i));
                }
                case '"' -> {
                    sink.setLength(0);
                    i = copyDoubleQuoted(sql, i, n, sink);
                }
                case '$' -> {
                    sink.setLength(0);
                    i = copyDollarQuote(sql, i, n, sink);
                }
                case '-' -> {
                    if (i + 1 < n && sql.charAt(i + 1) == '-') {
                        sink.setLength(0);
                        i = copyLineComment(sql, i, n, sink);
                    } else {
                        i++;
                    }
                }
                case '/' -> {
                    if (i + 1 < n && sql.charAt(i + 1) == '*') {
                        sink.setLength(0);
                        i = copyBlockComment(sql, i, n, sink);
                    } else {
                        i++;
                    }
                }
                default -> {
                    if (isIdentifierPart(c)) {
                        int start = i;
                        while (i < n && isIdentifierPart(sql.charAt(i))) {
                            i++;
                        }
                        if (i - start == len && sql.regionMatches(true, start, word, 0, len)) {
                            return true;
                        }
                    } else {
                        i++;
                    }
                }
            }
        }
        return false;
    }

    /** Skips leading whitespace and line/block comments, returning the first significant index. */
    private static int skipInsignificant(String sql, int i, int n) {
        StringBuilder sink = new StringBuilder();
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                sink.setLength(0);
                i = copyLineComment(sql, i, n, sink);
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                sink.setLength(0);
                i = copyBlockComment(sql, i, n, sink);
            } else {
                break;
            }
        }
        return i;
    }

    /** Whether the SQL has more than one top-level statement (a {@code ;} with content after it). */
    private static boolean hasTrailingStatement(String sql) {
        int n = sql.length();
        int i = 0;
        boolean sawSemicolon = false;
        StringBuilder sink = new StringBuilder();
        while (i < n) {
            char c = sql.charAt(i);
            switch (c) {
                case '\'', '"', '$' -> {
                    if (sawSemicolon) {
                        return true; // a literal after a semicolon begins another statement
                    }
                    sink.setLength(0);
                    i = c == '\''
                            ? copyString(sql, i, n, sink, isEscapeStringPrefix(sql, i))
                            : c == '"' ? copyDoubleQuoted(sql, i, n, sink) : copyDollarQuote(sql, i, n, sink);
                }
                case '-' -> {
                    if (i + 1 < n && sql.charAt(i + 1) == '-') {
                        sink.setLength(0);
                        i = copyLineComment(sql, i, n, sink);
                    } else {
                        i = consumeTopLevel(sawSemicolon, i);
                        if (i < 0) {
                            return true;
                        }
                    }
                }
                case '/' -> {
                    if (i + 1 < n && sql.charAt(i + 1) == '*') {
                        sink.setLength(0);
                        i = copyBlockComment(sql, i, n, sink);
                    } else {
                        i = consumeTopLevel(sawSemicolon, i);
                        if (i < 0) {
                            return true;
                        }
                    }
                }
                case ';' -> {
                    sawSemicolon = true;
                    i++;
                }
                default -> {
                    if (sawSemicolon && !Character.isWhitespace(c)) {
                        return true;
                    }
                    i++;
                }
            }
        }
        return false;
    }

    /** Returns {@code i + 1}, or -1 to signal trailing content was found after a semicolon. */
    private static int consumeTopLevel(boolean sawSemicolon, int i) {
        return sawSemicolon ? -1 : i + 1;
    }

    /**
     * The index at which a trailing clause (e.g. {@code RETURNING}) should be spliced into the first
     * statement: just past its last significant token, before any trailing line/block comment or a
     * top-level {@code ;} terminator. Whitespace and comments are not significant, so both
     * {@code "INSERT ... -- c"} and {@code "INSERT ...; -- c"} splice the clause before the comment
     * rather than inside it, where the server would ignore it (N1.12 F2). String literals,
     * quoted identifiers, and dollar-quoted bodies are significant and are stepped over as opaque units
     * so a {@code ;} or {@code --} inside them does not end the statement early.
     */
    public static int endOfFirstStatement(String sql) {
        int n = sql.length();
        int i = 0;
        int lastSignificant = 0;
        StringBuilder sink = new StringBuilder();
        while (i < n) {
            char c = sql.charAt(i);
            switch (c) {
                case '\'' -> {
                    sink.setLength(0);
                    i = copyString(sql, i, n, sink, isEscapeStringPrefix(sql, i));
                    lastSignificant = i;
                }
                case '"' -> {
                    sink.setLength(0);
                    i = copyDoubleQuoted(sql, i, n, sink);
                    lastSignificant = i;
                }
                case '$' -> {
                    sink.setLength(0);
                    i = copyDollarQuote(sql, i, n, sink);
                    lastSignificant = i;
                }
                case '-' -> {
                    if (i + 1 < n && sql.charAt(i + 1) == '-') {
                        sink.setLength(0);
                        i = copyLineComment(sql, i, n, sink); // comment: not significant
                    } else {
                        i++;
                        lastSignificant = i;
                    }
                }
                case '/' -> {
                    if (i + 1 < n && sql.charAt(i + 1) == '*') {
                        sink.setLength(0);
                        i = copyBlockComment(sql, i, n, sink); // comment: not significant
                    } else {
                        i++;
                        lastSignificant = i;
                    }
                }
                case ';' -> {
                    return lastSignificant; // end of the first top-level statement
                }
                default -> {
                    if (Character.isWhitespace(c)) {
                        i++; // whitespace: not significant
                    } else {
                        i++;
                        lastSignificant = i;
                    }
                }
            }
        }
        return lastSignificant;
    }
}
