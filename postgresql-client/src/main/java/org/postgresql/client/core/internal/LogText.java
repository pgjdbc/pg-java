package org.postgresql.client.core.internal;

import org.jspecify.annotations.Nullable;

/**
 * Makes text the server controls safe to put in a log line. A server error or notice can hold a
 * newline, and logged as is it would start what looks like a separate, driver-written entry.
 */
public final class LogText {

    private LogText() {}

    /** {@code text} with CR, LF, tab and other control characters written as escapes. */
    public static @Nullable String escape(@Nullable String text) {
        if (text == null) {
            return null;
        }
        int i = 0;
        while (i < text.length() && !Character.isISOControl(text.charAt(i))) {
            i++;
        }
        if (i == text.length()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length() + 8).append(text, 0, i);
        for (; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\r' -> out.append("\\r");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                default -> {
                    if (Character.isISOControl(c)) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
