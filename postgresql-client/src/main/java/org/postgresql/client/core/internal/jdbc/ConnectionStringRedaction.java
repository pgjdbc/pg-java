package org.postgresql.client.core.internal.jdbc;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.Redaction;

/**
 * Connection-string redaction for the JDBC and pgjdbc-compat layers. They build messages that quote
 * a caller-supplied URL, and a URL carries a password often enough that quoting one verbatim into
 * an exception or a log line leaks it (ADR-0010). {@code core.internal} is not exported to those
 * modules, so this is their entry point to the core redactor (ADR-0020 section 2).
 */
public final class ConnectionStringRedaction {

    private ConnectionStringRedaction() {}

    /** Redacts any password embedded in a connection URL's userinfo or parameters. */
    public static @Nullable String redactUrl(@Nullable String url) {
        return Redaction.redactUrl(url);
    }
}
