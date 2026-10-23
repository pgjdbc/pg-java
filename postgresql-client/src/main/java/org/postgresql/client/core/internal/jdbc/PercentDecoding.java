package org.postgresql.client.core.internal.jdbc;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.postgresql.client.core.PgConfigurationException;

/**
 * Decodes the {@code %XX} escapes in a connection-URL component, for the core parser and the
 * pgjdbc-compat driver alike. Only {@code %XX} is special; a {@code +} stays a {@code +}, as in libpq.
 */
public final class PercentDecoding {

    private PercentDecoding() {}

    /**
     * Decodes {@code s}, reading the escaped bytes as UTF-8. Characters outside the escapes are kept
     * whole: the decoders this replaced narrowed each one to a single byte whenever the component
     * also held a {@code %}, which mangled any non-ASCII character. A {@code %} not followed by two
     * hex digits is refused, as libpq does; the message gives its position, not the value, which can
     * be a password.
     */
    public static String decode(String s) {
        int percent = s.indexOf('%');
        if (percent < 0) {
            return s;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(s.length());
        bytes.writeBytes(s.substring(0, percent).getBytes(StandardCharsets.UTF_8));
        int i = percent;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '%') {
                int high = i + 2 < s.length() ? Character.digit(s.charAt(i + 1), 16) : -1;
                int low = high >= 0 ? Character.digit(s.charAt(i + 2), 16) : -1;
                if (low < 0) {
                    throw new PgConfigurationException(
                            "invalid percent-encoding at position " + i + " of a connection URL component");
                }
                bytes.write(high << 4 | low);
                i += 3;
            } else {
                int next = s.indexOf('%', i);
                int end = next < 0 ? s.length() : next;
                bytes.writeBytes(s.substring(i, end).getBytes(StandardCharsets.UTF_8));
                i = end;
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
