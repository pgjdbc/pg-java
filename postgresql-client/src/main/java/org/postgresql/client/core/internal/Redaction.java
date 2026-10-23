package org.postgresql.client.core.internal;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Redacts secrets from text destined for logs or {@code toString} output (ADR-0010).
 * Nothing that reveals a password is ever logged.
 */
public final class Redaction {

    /** The placeholder substituted for a redacted secret. */
    public static final String REDACTED = "***";

    // password= / sslpassword= in key-value or query-string form. A quoted key-value value runs to
    // its closing quote, spaces and all; an unquoted one to the next '&' or whitespace.
    private static final Pattern PASSWORD_PARAM =
            Pattern.compile("(?i)((?:password|sslpassword)\\s*=\\s*)('(?:[^'\\\\]|\\\\.)*'?|[^&\\s]*)");

    private Redaction() {}

    /** Redacts any password embedded in a connection URL's userinfo or parameters. */
    public static @Nullable String redactUrl(@Nullable String url) {
        if (url == null) {
            return null;
        }
        String redacted = redactUserinfoPassword(url);
        return PASSWORD_PARAM.matcher(redacted).replaceAll("$1" + REDACTED);
    }

    /**
     * Replaces everything from the first ':' after "//" to the last '@'. A password may itself hold
     * '/', '@', '?' or whitespace, so no narrower rule finds its end; when the '@' turns out to be in
     * the query instead, this redacts too much, which is the safe way to be wrong.
     */
    private static String redactUserinfoPassword(String url) {
        int authority = url.indexOf("//");
        if (authority < 0) {
            return url;
        }
        int colon = url.indexOf(':', authority + 2);
        int at = url.lastIndexOf('@');
        if (colon < 0 || at < colon) {
            return url;
        }
        return url.substring(0, colon + 1) + REDACTED + url.substring(at);
    }
}
