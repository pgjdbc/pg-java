package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code NoticeResponse} ('N'): a non-fatal notice the core layer delivers
 * on the warning/notice channel rather than throwing (ADR-0007). Same field set as
 * {@link ErrorResponse}.
 */
public record NoticeResponse(ErrorOrNotice fields) implements BackendMessage {

    public static NoticeResponse decode(PgReadBuffer payload) {
        return new NoticeResponse(ErrorOrNotice.decode(payload));
    }
}
