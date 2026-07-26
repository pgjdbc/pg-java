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

    // Password in a URI userinfo: scheme://user:PASSWORD@host
    private static final Pattern USERINFO_PASSWORD = Pattern.compile("(//[^/@:\\s]+:)[^@/\\s]*(@)");

    // password= / sslpassword= in key-value or query-string form.
    private static final Pattern PASSWORD_PARAM = Pattern.compile("(?i)((?:password|sslpassword)=)[^&;\\s]*");

    private Redaction() {}

    /** Redacts any password embedded in a connection URL's userinfo or parameters. */
    public static @Nullable String redactUrl(@Nullable String url) {
        if (url == null) {
            return null;
        }
        String redacted = USERINFO_PASSWORD.matcher(url).replaceAll("$1" + REDACTED + "$2");
        return PASSWORD_PARAM.matcher(redacted).replaceAll("$1" + REDACTED);
    }
}
