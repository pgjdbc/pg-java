package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code ErrorResponse} ('E'): a failure the core layer maps to the public
 * exception tree (ADR-0007). Carries the full {@link ErrorOrNotice} field set.
 */
public record ErrorResponse(ErrorOrNotice fields) implements BackendMessage {

    public static ErrorResponse decode(PgReadBuffer payload) {
        return new ErrorResponse(ErrorOrNotice.decode(payload));
    }
}
