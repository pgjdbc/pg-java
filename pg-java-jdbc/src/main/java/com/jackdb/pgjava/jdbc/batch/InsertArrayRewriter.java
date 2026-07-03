package com.jackdb.pgjava.jdbc.batch;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The v1 built-in {@link BatchArrayRewriter} (ADR-0014): rewrites a strict single-row,
 * all-placeholder {@code INSERT ... VALUES} into one array-parameterized statement.
 *
 * <pre>{@code
 * INSERT INTO t (a, b, c) VALUES (?, ?, ?)
 *   ->  INSERT INTO t (a, b, c) SELECT * FROM unnest(?, ?, ?)
 * }</pre>
 *
 * <p>Each column's {@code ?} becomes one array parameter (in column order), so a batch of N rows is
 * bound as M arrays of length N and executed once. Counts are {@link CountSemantics#ONE_PER_ELEMENT}
 * (every {@code VALUES} row inserts exactly one row).
 *
 * <p>The recognizer is deliberately strict and fails safe: it declines (returns empty, so the batch
 * runs normally) on anything it does not fully recognize -- no explicit column list, a {@code VALUES}
 * item that is not a bare {@code ?} (an expression, literal, {@code DEFAULT}, or a cast such as
 * {@code ?::int}), multiple {@code VALUES} rows, {@code RETURNING}, {@code ON CONFLICT}, an
 * {@code AS} alias, a trailing statement, or a placeholder count that does not match the column count.
 *
 * <p>This is a pure SQL-shape transform and is type-blind. Type-based exclusions (a column whose type
 * has no array form, or an array-typed column that would need a two-dimensional array) are enforced by
 * the executor when it resolves parameter types, not here.
 */
public final class InsertArrayRewriter implements BatchArrayRewriter {

    /** The stable, versioned id (ADR-0014): the grammar of this id must not change once released. */
    public static final String ID = "builtin/insert@1";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<RewriteResult> rewrite(String sql, int parameterCount) {
        if (sql == null || parameterCount <= 0) {
            return Optional.empty();
        }
        List<Token> tokens = tokenize(sql);
        if (tokens == null) {
            return Optional.empty();
        }
        return match(sql, tokens, parameterCount);
    }

    /**
     * Matches the strict {@code INSERT INTO <table> (<cols>) VALUES (<placeholders>)} shape, returning
     * the rewrite or empty to decline. Reproduces the original table reference and column-list text
     * verbatim (preserving quoting) and appends {@code SELECT * FROM unnest(?, ...)}.
     */
    private static Optional<RewriteResult> match(String sql, List<Token> t, int parameterCount) {
        int i = 0;
        if (!isWord(sql, t, i, "insert") || !isWord(sql, t, i + 1, "into")) {
            return Optional.empty();
        }
        i += 2;

        // Table reference: ident ('.' ident)* -- schema/catalog qualification. No AS alias in v1.
        if (!isName(t, i)) {
            return Optional.empty();
        }
        int tableStart = t.get(i).start();
        int tableEnd = t.get(i).end();
        i++;
        while (is(t, i, Kind.DOT)) {
            if (!isName(t, i + 1)) {
                return Optional.empty();
            }
            tableEnd = t.get(i + 1).end();
            i += 2;
        }

        // Column list: '(' ident (',' ident)* ')'
        if (!is(t, i, Kind.LPAREN)) {
            return Optional.empty();
        }
        int colListStart = t.get(i).start();
        i++;
        int columns = 0;
        while (true) {
            if (!isName(t, i)) {
                return Optional.empty();
            }
            columns++;
            i++;
            if (is(t, i, Kind.COMMA)) {
                i++;
                continue;
            }
            break;
        }
        if (!is(t, i, Kind.RPAREN)) {
            return Optional.empty();
        }
        int colListEnd = t.get(i).end();
        i++;

        // VALUES '(' '?' (',' '?')* ')'
        if (!isWord(sql, t, i, "values")) {
            return Optional.empty();
        }
        i++;
        if (!is(t, i, Kind.LPAREN)) {
            return Optional.empty();
        }
        i++;
        int placeholders = 0;
        while (true) {
            if (!is(t, i, Kind.PARAM)) {
                return Optional.empty(); // non-placeholder VALUES item (expression, literal, cast, DEFAULT)
            }
            placeholders++;
            i++;
            if (is(t, i, Kind.COMMA)) {
                i++;
                continue;
            }
            break;
        }
        if (!is(t, i, Kind.RPAREN)) {
            return Optional.empty();
        }
        i++;

        // Only an optional trailing ';' may follow: no second VALUES row, RETURNING, ON CONFLICT, etc.
        if (is(t, i, Kind.SEMI)) {
            i++;
        }
        if (i != t.size()) {
            return Optional.empty();
        }

        if (columns == 0 || placeholders != columns || placeholders != parameterCount) {
            return Optional.empty();
        }

        String table = sql.substring(tableStart, tableEnd);
        String columnList = sql.substring(colListStart, colListEnd);
        String rewritten =
                "INSERT INTO " + table + " " + columnList + " SELECT * FROM unnest(" + placeholderList(columns) + ")";

        int[] sources = new int[columns];
        for (int j = 0; j < columns; j++) {
            sources[j] = j; // array j is fed by original per-row parameter j (identity: column order)
        }
        return Optional.of(new RewriteResult(rewritten, sources, CountSemantics.ONE_PER_ELEMENT));
    }

    private static String placeholderList(int count) {
        StringBuilder b = new StringBuilder(count * 3);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                b.append(", ");
            }
            b.append('?');
        }
        return b.toString();
    }

    // --- Tokenizer -------------------------------------------------------------------------------

    private enum Kind {
        WORD,
        QUOTED,
        LPAREN,
        RPAREN,
        COMMA,
        DOT,
        PARAM,
        SEMI,
        OTHER
    }

    private record Token(Kind kind, int start, int end) {}

    private static boolean is(List<Token> t, int i, Kind kind) {
        return i < t.size() && t.get(i).kind() == kind;
    }

    /** Whether token {@code i} is a name: an unquoted word or a double-quoted identifier. */
    private static boolean isName(List<Token> t, int i) {
        return is(t, i, Kind.WORD) || is(t, i, Kind.QUOTED);
    }

    /** Whether token {@code i} is the given unquoted keyword, compared case-insensitively. */
    private static boolean isWord(String sql, List<Token> t, int i, String keyword) {
        if (!is(t, i, Kind.WORD)) {
            return false;
        }
        Token token = t.get(i);
        return token.end() - token.start() == keyword.length()
                && sql.regionMatches(true, token.start(), keyword, 0, keyword.length());
    }

    /**
     * Splits {@code sql} into a minimal token stream, skipping whitespace and line/block comments and
     * copying through the structurally-relevant tokens. Strings, dollar-quoted strings, numbers, and
     * any other symbol become {@link Kind#OTHER} so the matcher rejects them. Returns {@code null} on
     * an unterminated string, comment, or dollar-quote (malformed input -> decline).
     */
    private static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i = skipLineComment(sql, i, n);
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = skipBlockComment(sql, i, n);
                if (i < 0) {
                    return null;
                }
            } else if (c == '\'') {
                int e = skipSingleQuoted(sql, i, n);
                if (e < 0) {
                    return null;
                }
                tokens.add(new Token(Kind.OTHER, i, e));
                i = e;
            } else if (c == '"') {
                int e = skipDoubleQuoted(sql, i, n);
                if (e < 0) {
                    return null;
                }
                tokens.add(new Token(Kind.QUOTED, i, e));
                i = e;
            } else if (c == '$') {
                int e = skipDollarQuote(sql, i, n);
                if (e < 0) {
                    return null; // opens a dollar-quote tag that never closes
                }
                tokens.add(new Token(Kind.OTHER, i, e));
                i = e;
            } else if (isIdentifierStart(c)) {
                int start = i;
                i++;
                while (i < n && isIdentifierPart(sql.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(Kind.WORD, start, i));
            } else {
                Kind kind =
                        switch (c) {
                            case '(' -> Kind.LPAREN;
                            case ')' -> Kind.RPAREN;
                            case ',' -> Kind.COMMA;
                            case '.' -> Kind.DOT;
                            case '?' -> Kind.PARAM;
                            case ';' -> Kind.SEMI;
                            default -> Kind.OTHER;
                        };
                tokens.add(new Token(kind, i, i + 1));
                i++;
            }
        }
        return tokens;
    }

    private static int skipLineComment(String sql, int i, int n) {
        while (i < n && sql.charAt(i) != '\n') {
            i++;
        }
        return i;
    }

    /** Skips a (nesting) block comment; returns the index past its close, or -1 if unterminated. */
    private static int skipBlockComment(String sql, int i, int n) {
        int depth = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                depth++;
                i += 2;
            } else if (c == '*' && i + 1 < n && sql.charAt(i + 1) == '/') {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else {
                i++;
            }
        }
        return -1;
    }

    /** Skips a single-quoted string (with {@code ''} escapes); returns the index past it, or -1. */
    private static int skipSingleQuoted(String sql, int i, int n) {
        i++; // opening quote
        while (i < n) {
            if (sql.charAt(i) == '\'') {
                if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    /** Skips a double-quoted identifier (with {@code ""} escapes); returns the index past it, or -1. */
    private static int skipDoubleQuoted(String sql, int i, int n) {
        i++; // opening quote
        while (i < n) {
            if (sql.charAt(i) == '"') {
                if (i + 1 < n && sql.charAt(i + 1) == '"') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    /**
     * If {@code i} opens a dollar-quoted string ({@code $tag$ ... $tag$}), returns the index past its
     * close (or -1 if it never closes); if {@code i} is a lone {@code $}, returns {@code i + 1}.
     */
    private static int skipDollarQuote(String sql, int i, int n) {
        int j = i + 1;
        int tagEnd = -1;
        if (j < n && sql.charAt(j) == '$') {
            tagEnd = j; // empty tag $$
        } else if (j < n && (Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '_')) {
            j++;
            while (j < n && isIdentifierPart(sql.charAt(j))) {
                j++;
            }
            if (j < n && sql.charAt(j) == '$') {
                tagEnd = j;
            }
        }
        if (tagEnd < 0) {
            return i + 1; // a lone '$', not a dollar-quote open
        }
        String tag = sql.substring(i, tagEnd + 1);
        int close = sql.indexOf(tag, tagEnd + 1);
        return close < 0 ? -1 : close + tag.length();
    }

    private static boolean isIdentifierStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}
