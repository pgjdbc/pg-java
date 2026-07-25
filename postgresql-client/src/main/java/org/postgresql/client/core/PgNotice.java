package org.postgresql.client.core;

/**
 * A non-fatal notice or warning from the server ({@code NoticeResponse}), delivered on
 * a separate channel that never throws (ADR-0007). Wraps the same field set as an
 * error.
 */
public record PgNotice(PgServerMessage fields) {

    public String severity() {
        return fields.severity();
    }

    public String sqlState() {
        return fields.sqlState();
    }

    /** The primary notice text. */
    public String message() {
        return fields.message();
    }
}
