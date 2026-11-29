package org.postgresql.client.jdbc.sql;

/**
 * PostgreSQL lexical primitives shared by the JDBC layer's SQL scanners (the {@code SqlParser}
 * rewriter and the batch {@code InsertShape} recognizer), so the quoting/comment grammar is
 * implemented once. This package is not exported.
 *
 * <p>Each {@code skip*} method takes the index of the construct's opening character and the
 * exclusive region end, and returns the index just past the construct, or {@code -1} when the
 * construct never terminates. Callers choose their unterminated policy: the rewriter copies the
 * remainder verbatim, the recognizer declines.
 */
public final class SqlLexing {

    private SqlLexing() {}

    /** Whether the {@code '} at {@code i} opens an {@code E'...'} escape string. */
    public static boolean isEscapeStringPrefix(String sql, int i) {
        if (i == 0) {
            return false;
        }
        char prev = sql.charAt(i - 1);
        if (prev != 'e' && prev != 'E') {
            return false;
        }
        // The 'e' must be a standalone prefix, not the tail of an identifier such as "case".
        if (i < 2) {
            return true;
        }
        // '$' too: PostgreSQL identifiers may contain it after the first character, so the 'e' of
        // x$e'..' ends the identifier x$e and the quote opens a plain string.
        return !isIdentifierPart(sql, i - 2);
    }

    /**
     * Whether the character at {@code i} continues an identifier as the backend sees it: an ASCII
     * letter, digit, {@code _} or {@code $}, or any non-ASCII character. An unpaired surrogate is
     * not one, since it goes out as {@code ?}.
     */
    private static boolean isIdentifierPart(String sql, int i) {
        char c = sql.charAt(i);
        if (c < 0x80) {
            return Character.isLetterOrDigit(c) || c == '_' || c == '$';
        }
        return !isUnpairedSurrogate(sql, i);
    }

    private static boolean isUnpairedSurrogate(String sql, int i) {
        char c = sql.charAt(i);
        if (Character.isHighSurrogate(c)) {
            return i + 1 >= sql.length() || !Character.isLowSurrogate(sql.charAt(i + 1));
        }
        if (Character.isLowSurrogate(c)) {
            return i == 0 || !Character.isHighSurrogate(sql.charAt(i - 1));
        }
        return false;
    }

    /**
     * Whether the {@code $} at {@code i} continues an identifier ({@code x$b$} is one identifier to
     * the backend, not {@code x} and a dollar quote): the run of identifier characters before it
     * starts with a letter, {@code _} or non-ASCII character rather than a digit or {@code $}.
     */
    private static boolean continuesIdentifier(String sql, int i) {
        int j = i;
        while (j > 0 && isIdentifierPart(sql, j - 1)) {
            j--;
        }
        if (j == i) {
            return false;
        }
        char first = sql.charAt(j);
        return !(first == '$' || (first >= '0' && first <= '9'));
    }

    /**
     * Skips the quoted string, quoted identifier, dollar-quoted string or comment opening at
     * {@code i}: returns the index just past it, {@code end} if it never terminates, or {@code i}
     * itself when none opens there. For scanners that only need to step over these constructs.
     */
    public static int skipLexeme(String sql, int i, int end) {
        char c = sql.charAt(i);
        int next;
        if (c == '\'') {
            next = skipSingleQuoted(sql, i, end, isEscapeStringPrefix(sql, i));
        } else if (c == '"') {
            next = skipDoubleQuoted(sql, i, end);
        } else if (c == '$') {
            next = skipDollarQuote(sql, i, end);
            if (next == i + 1) {
                return i; // a lone '$', not a quote
            }
        } else if (c == '-' && i + 1 < end && sql.charAt(i + 1) == '-') {
            next = skipLineComment(sql, i, end);
        } else if (c == '/' && i + 1 < end && sql.charAt(i + 1) == '*') {
            next = skipBlockComment(sql, i, end);
        } else {
            return i;
        }
        return next < 0 ? end : next;
    }

    /**
     * Skips the single-quoted string opening at {@code i} (with {@code ''} escapes and, when
     * {@code escapeString}, {@code E'...'} backslash escapes); returns the index past the closing
     * quote, or -1 if unterminated.
     */
    public static int skipSingleQuoted(String sql, int i, int end, boolean escapeString) {
        i++; // opening quote
        while (i < end) {
            char c = sql.charAt(i);
            if (c == '\\' && escapeString && i + 1 < end) {
                i += 2;
                continue;
            }
            if (c == '\'') {
                if (i + 1 < end && sql.charAt(i + 1) == '\'') {
                    i += 2; // doubled quote: an escaped quote, stay in the string
                    continue;
                }
                int continued = continuationQuote(sql, i + 1, end);
                if (continued < 0) {
                    return i + 1;
                }
                i = continued + 1; // 'a'<newline>'b' is one string, keeping E'' rules if it had them
                continue;
            }
            i++;
        }
        return -1;
    }

    /**
     * The index of the quote that continues a string closed just before {@code i}: whitespace
     * holding at least one newline (line comments allowed), then a quote. -1 when none follows.
     */
    private static int continuationQuote(String sql, int i, int end) {
        boolean newline = false;
        while (i < end) {
            char c = sql.charAt(i);
            if (c == '\n' || c == '\r') {
                newline = true;
                i++;
            } else if (c == ' ' || c == '\t' || c == '\f' || c == '\u000B') {
                i++;
            } else if (c == '-' && i + 1 < end && sql.charAt(i + 1) == '-') {
                i = skipLineComment(sql, i, end);
            } else {
                return newline && c == '\'' ? i : -1;
            }
        }
        return -1;
    }

    /**
     * Skips the double-quoted identifier opening at {@code i} (with {@code ""} escapes); returns
     * the index past the closing quote, or -1 if unterminated.
     */
    public static int skipDoubleQuoted(String sql, int i, int end) {
        i++; // opening quote
        while (i < end) {
            if (sql.charAt(i) == '"') {
                if (i + 1 < end && sql.charAt(i + 1) == '"') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    /** Skips a {@code --} line comment; returns the index of the terminating newline (or {@code end}). */
    public static int skipLineComment(String sql, int i, int end) {
        while (i < end && sql.charAt(i) != '\n') {
            i++;
        }
        return i;
    }

    /**
     * Skips the (nesting, as in PostgreSQL) block comment opening at {@code i}; returns the index
     * past the final close, or -1 if unterminated.
     */
    public static int skipBlockComment(String sql, int i, int end) {
        int depth = 0;
        while (i < end) {
            char c = sql.charAt(i);
            if (c == '/' && i + 1 < end && sql.charAt(i + 1) == '*') {
                depth++;
                i += 2;
            } else if (c == '*' && i + 1 < end && sql.charAt(i + 1) == '/') {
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

    /**
     * Handles the {@code $} at {@code i}: when it opens a dollar-quoted string
     * ({@code $tag$ ... $tag$}), returns the index past the closing tag, or -1 if the string never
     * closes; when it is a lone {@code $} (not an open tag), returns {@code i + 1}.
     */
    public static int skipDollarQuote(String sql, int i, int end) {
        if (continuesIdentifier(sql, i)) {
            return i + 1;
        }
        int tagEnd = dollarTagEnd(sql, i, end);
        if (tagEnd < 0) {
            return i + 1; // a lone '$', not a dollar-quote open
        }
        String tag = sql.substring(i, tagEnd + 1); // includes both $ delimiters of the open tag
        int close = sql.indexOf(tag, tagEnd + 1);
        return close < 0 ? -1 : close + tag.length();
    }

    /** If {@code i} starts a dollar-quote open tag, returns the index of its closing {@code $}, else -1. */
    private static int dollarTagEnd(String sql, int i, int end) {
        int j = i + 1;
        if (j < end && sql.charAt(j) == '$') {
            return j; // empty tag $$
        }
        if (j < end && isDollarTagStart(sql.charAt(j)) && !isUnpairedSurrogate(sql, j)) {
            j++;
            while (j < end && isDollarTagPart(sql.charAt(j)) && !isUnpairedSurrogate(sql, j)) {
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
     * {@link Character#isLetter} rejects, so callers' keyword identifier classes are deliberately
     * not reused here.
     */
    private static boolean isDollarTagStart(char c) {
        return Character.isLetter(c) || c == '_' || c >= 0x80;
    }

    /** Whether {@code c} may continue a dollar-quote tag: a start character or an ASCII digit. */
    private static boolean isDollarTagPart(char c) {
        return isDollarTagStart(c) || (c >= '0' && c <= '9');
    }
}
