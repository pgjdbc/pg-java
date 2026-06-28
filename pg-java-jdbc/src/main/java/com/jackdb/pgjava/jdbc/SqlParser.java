package com.jackdb.pgjava.jdbc;

import java.util.Locale;
import java.util.Map;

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

    /** A small map of JDBC {@code {fn name(...)}} functions that need a PostgreSQL spelling. */
    private static final Map<String, String> FN_RENAMES = Map.ofEntries(
            Map.entry("ifnull", "coalesce"),
            Map.entry("dayofmonth", "extract(day from"),
            Map.entry("user", "current_user"),
            Map.entry("database", "current_database"),
            Map.entry("locate", "position"));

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
        if (j < end && (Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '_')) {
            j++;
            while (j < end && isIdentifierPart(sql.charAt(j))) {
                j++;
            }
            if (j < end && sql.charAt(j) == '$') {
                return j;
            }
        }
        return -1;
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
                // Unknown clause: emit the body unchanged.
                prefix = "";
            }
        }

        StringBuilder body = new StringBuilder();
        int after = lex(sql, bodyStart, end, body, state, true, replace, true);
        out.append(prefix)
                .append(fn ? translateFn(body.toString()) : body.toString())
                .append(suffix);
        return after < end ? after + 1 : end; // consume the closing '}'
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

    /** Applies a small set of {@code {fn ...}} name translations; passes other bodies through. */
    private static String translateFn(String body) {
        int paren = body.indexOf('(');
        if (paren < 0) {
            return body;
        }
        String name = body.substring(0, paren).trim().toLowerCase(Locale.ROOT);
        String replacement = FN_RENAMES.get(name);
        if (replacement == null) {
            return body;
        }
        return replacement + body.substring(paren);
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
}
