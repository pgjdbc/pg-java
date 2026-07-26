package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;

/**
 * A non-fatal notice or warning from the server ({@code NoticeResponse}), delivered on
 * a separate channel that never throws (ADR-0007). Wraps the same field set as an
 * error.
 */
public record PgNotice(PgServerMessage fields) {

    public @Nullable String severity() {
        return fields.severity();
    }

    public @Nullable String sqlState() {
        return fields.sqlState();
    }

    /** The primary notice text. */
    public @Nullable String message() {
        return fields.message();
    }
}
