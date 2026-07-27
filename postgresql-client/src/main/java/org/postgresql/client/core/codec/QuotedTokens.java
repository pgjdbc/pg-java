package org.postgresql.client.core.codec;

/**
 * Splits the comma-separated body of a PostgreSQL composite or range literal into its tokens.
 *
 * <p>The rules are the server's, and they are shared by both forms: a token may be double-quoted,
 * inside quotes a backslash escapes the next character and {@code ""} is one quote, and a comma only
 * separates outside quotes. Whether a token was quoted matters to the caller -- for a composite it
 * is what tells an empty field apart from SQL NULL -- so it is reported alongside the value.
 *
 * <p>One scanner rather than one per literal form: these escape rules are easy to write subtly
 * differently, and a second copy is a second one to get wrong.
 */
final class QuotedTokens {

    private QuotedTokens() {}

    /** Receives each token in order, with whether it appeared in double quotes. */
    interface Handler {
        void token(String value, boolean quoted);
    }

    /** Splits {@code inner} -- the literal's body, with its surrounding delimiters already removed. */
    static void split(String inner, Handler handler) {
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean tokenQuoted = false;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (quoted) {
                if (c == '\\' && i + 1 < inner.length()) {
                    current.append(inner.charAt(++i));
                } else if (c == '"' && i + 1 < inner.length() && inner.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                quoted = true;
                tokenQuoted = true;
            } else if (c == ',') {
                handler.token(current.toString(), tokenQuoted);
                current.setLength(0);
                tokenQuoted = false;
            } else {
                current.append(c);
            }
        }
        handler.token(current.toString(), tokenQuoted);
    }
}
