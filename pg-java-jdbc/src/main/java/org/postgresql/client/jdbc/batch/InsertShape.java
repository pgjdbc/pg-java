package org.postgresql.client.jdbc.batch;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.postgresql.client.jdbc.sql.SqlLexing;

/**
 * Recognizer for the strict single-row, all-placeholder {@code INSERT ... VALUES} shape shared by the
 * batch rewriters (ADR-0014, ADR-0016). Given the user's SQL and the per-row parameter count, it
 * returns the table reference text, the column-list text (both reproduced verbatim to preserve
 * quoting), and the column count, or empty to decline.
 *
 * <p>The recognizer is deliberately strict and fails safe: it declines (returns empty, so the batch
 * runs statement-by-statement) on anything it does not fully recognize -- no explicit column list, a
 * {@code VALUES} item that is not a bare {@code ?} (an expression, literal, {@code DEFAULT}, or a cast
 * such as {@code ?::int}), multiple {@code VALUES} rows, {@code RETURNING}, {@code ON CONFLICT}, an
 * {@code AS} alias, a trailing statement, or a placeholder count that does not match either the column
 * count or the batch's per-row parameter count.
 *
 * <p>This is a pure SQL-shape recognizer and is type-blind. Type-based exclusions are left to the
 * executor that resolves parameter types.
 */
final class InsertShape {

    /**
     * A recognized INSERT: the table reference and column-list substrings (verbatim, including any
     * quoting) and the number of columns, which equals both the placeholder count and the per-row
     * parameter count.
     */
    record Match(String tableText, String columnListText, int columnCount) {}

    private InsertShape() {}

    /**
     * Recognizes {@code sql} -- a single statement carrying {@code parameterCount} '?' placeholders per
     * batch row -- as the strict {@code INSERT INTO <table> (<cols>) VALUES (<placeholders>)} shape, or
     * returns empty to decline.
     */
    static Optional<Match> recognize(String sql, int parameterCount) {
        if (sql == null || parameterCount <= 0) {
            return Optional.empty();
        }
        List<Token> tokens = tokenize(sql);
        if (tokens == null) {
            return Optional.empty();
        }
        return match(sql, tokens, parameterCount);
    }

    private static Optional<Match> match(String sql, List<Token> t, int parameterCount) {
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
        return Optional.of(new Match(table, columnList, columns));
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
     * an unterminated string, comment, or dollar-quote (malformed input -> decline). The
     * quoting/comment grammar lives in {@link SqlLexing}, shared with the SqlParser rewriter.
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
                i = SqlLexing.skipLineComment(sql, i, n);
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = SqlLexing.skipBlockComment(sql, i, n);
                if (i < 0) {
                    return null;
                }
            } else if (c == '\'') {
                int e = SqlLexing.skipSingleQuoted(sql, i, n, SqlLexing.isEscapeStringPrefix(sql, i));
                if (e < 0) {
                    return null;
                }
                tokens.add(new Token(Kind.OTHER, i, e));
                i = e;
            } else if (c == '"') {
                int e = SqlLexing.skipDoubleQuoted(sql, i, n);
                if (e < 0) {
                    return null;
                }
                tokens.add(new Token(Kind.QUOTED, i, e));
                i = e;
            } else if (c == '$') {
                int e = SqlLexing.skipDollarQuote(sql, i, n);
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

    private static boolean isIdentifierStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}
