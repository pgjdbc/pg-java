package org.postgresql.client.protocol.message;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code FunctionCallResponse} ('V'): the result of a legacy fastpath
 * function call. An int32 result length (-1 for SQL NULL) followed by the value bytes.
 *
 * @param result the raw result bytes, or {@code null} for SQL NULL
 */
public record FunctionCallResponse(byte @Nullable [] result) implements BackendMessage {

    private static final int NULL_LENGTH = -1;

    public static FunctionCallResponse decode(PgReadBuffer payload) {
        int length = payload.readInt();
        if (length == NULL_LENGTH) {
            return new FunctionCallResponse(null);
        }
        if (length < 0) {
            throw new ProtocolException("invalid FunctionCallResponse result length: " + length);
        }
        return new FunctionCallResponse(payload.readBytes(length));
    }

    public boolean isNull() {
        return result == null;
    }
}
