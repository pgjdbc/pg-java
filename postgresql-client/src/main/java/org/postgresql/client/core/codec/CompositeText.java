package org.postgresql.client.core.codec;

import org.postgresql.client.core.Experimental;

/**
 * Renders a single field into a composite (row-type) literal, quoting and escaping as the server's
 * record input syntax requires. The inverse of the field parser in {@code UserTypeCodecs.CompositeCodec}:
 * a field is wrapped in double quotes when it is empty or contains a structural character
 * ({@code ( ) ,}), a quote, a backslash, or whitespace, with {@code "} and {@code \} doubled inside.
 * A SQL NULL field is the empty, unquoted token and is handled by the caller (it never reaches here).
 */
@Experimental
public final class CompositeText {

    private CompositeText() {}

    /** Appends one already-rendered field value to a composite literal, quoting/escaping as needed. */
    public static void appendField(StringBuilder out, String text) {
        if (!needsQuoting(text)) {
            out.append(text);
            return;
        }
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append(c); // double the quote/backslash
            }
            out.append(c);
        }
        out.append('"');
    }

    private static boolean needsQuoting(String text) {
        if (text.isEmpty()) {
            return true; // an empty, unquoted field would be read as SQL NULL
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == ')' || c == ',' || c == '"' || c == '\\' || Character.isWhitespace(c)) {
                return true;
            }
        }
        return false;
    }
}
