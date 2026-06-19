package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.ErrorOrNotice;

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
}
