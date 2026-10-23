package org.postgresql.util;

import java.util.HashMap;
import java.util.Map;

/**
 * Converts {@code hstore} values between their PostgreSQL text representation and {@code Map},
 * matching pgjdbc's class of the same name: {@link #fromString} parses the server's
 * {@code "k"=>"v", ...} form (values may be {@code NULL}), and {@link #toString(Map)} renders a
 * literal the server parses back, escaping {@code "} and {@code \} in keys and values.
 *
 * <p>pgjdbc's byte-level {@code fromBytes}/{@code toBytes} overloads are not provided: their
 * signatures take {@code org.postgresql.core.Encoding}, which this compat surface does not ship.
 */
public final class HStoreConverter {

    private HStoreConverter() {}

    /**
     * Parses the server's hstore text form into a map; a {@code NULL} value becomes Java null.
     *
     * @throws IllegalArgumentException if the text is truncated
     */
    public static Map<String, Object> fromString(String s) {
        try {
            return parse(s);
        } catch (IndexOutOfBoundsException e) {
            // Text cut off inside a token. The signature allows no checked exception, so report it
            // as the bad argument it is rather than as an index error from deep in the parser.
            throw new IllegalArgumentException("malformed hstore text: truncated", e);
        }
    }

    private static Map<String, Object> parse(String s) {
        Map<String, Object> result = new HashMap<>();
        int length = s.length();
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        while (pos < length) {
            int start = s.indexOf('"', pos);
            if (start == -1) {
                break; // nothing but separators/whitespace remains
            }
            sb.setLength(0);
            int keyEnd = appendUntilQuote(sb, s, start);
            String key = sb.toString();
            pos = keyEnd + 3; // skip the closing quote and '=>'
            Object value;
            if (s.charAt(pos) == 'N') {
                value = null;
                pos += 4; // skip 'NULL'
            } else {
                sb.setLength(0);
                pos = appendUntilQuote(sb, s, pos) + 1;
                value = sb.toString();
            }
            result.put(key, value);
        }
        return result;
    }

    /** Appends the quoted token starting at {@code start} (a {@code "}), returning the closing quote's index. */
    private static int appendUntilQuote(StringBuilder sb, String s, int start) {
        int pos = start + 1;
        while (true) {
            char c = s.charAt(pos);
            if (c == '"') {
                return pos;
            }
            if (c == '\\') {
                pos++;
                c = s.charAt(pos);
            }
            sb.append(c);
            pos++;
        }
    }

    /** Renders a map as an hstore literal; a null value renders as {@code NULL}. */
    public static String toString(Map<?, ?> map) {
        if (map.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(map.size() * 8);
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            appendEscaped(sb, entry.getKey());
            sb.append("=>");
            appendEscaped(sb, entry.getValue());
        }
        return sb.toString();
    }

    private static void appendEscaped(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("NULL");
            return;
        }
        String s = value.toString();
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\');
            }
            sb.append(c);
        }
        sb.append('"');
    }
}
