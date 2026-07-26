package org.postgresql.client.core.internal;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.PgNotice;
import org.postgresql.client.core.PgServerMessage;
import org.postgresql.client.protocol.message.ErrorOrNotice;

/**
 * Converts protocol-level {@code ErrorResponse}/{@code NoticeResponse} fields into the
 * public {@link PgServerMessage} carrier, keeping protocol types out of the public API.
 */
public final class ServerErrors {

    private ServerErrors() {}

    public static PgServerMessage toServerMessage(ErrorOrNotice fields) {
        return new PgServerMessage(
                fields.severity(),
                fields.severityNonLocalized(),
                fields.sqlState(),
                fields.message(),
                fields.detail(),
                fields.hint(),
                fields.position(),
                fields.internalPosition(),
                fields.internalQuery(),
                fields.where(),
                fields.schema(),
                fields.table(),
                fields.column(),
                fields.dataTypeName(),
                fields.constraint(),
                fields.file(),
                fields.line(),
                fields.routine());
    }

    public static PgNotice toNotice(ErrorOrNotice fields) {
        return new PgNotice(toServerMessage(fields));
    }

    /**
     * A synthetic {@code ERROR}-severity {@link PgServerMessage} for a driver-detected condition (one
     * the server did not itself report), carrying only a SQLSTATE and message.
     */
    public static PgServerMessage client(String sqlState, @Nullable String message) {
        return new PgServerMessage(
                "ERROR", "ERROR", sqlState, message, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);
    }
}
