package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code ReadyForQuery} ('Z'): the server is ready for a new query and
 * reports the current transaction status as a single byte.
 *
 * <p>The raw status byte is retained as-is; {@link #status()} interprets it (and
 * raises on an unrecognized value), keeping decoding itself non-failing.
 */
public record ReadyForQuery(byte transactionStatusCode) implements BackendMessage {

    public static ReadyForQuery decode(PgReadBuffer payload) {
        return new ReadyForQuery(payload.readByte());
    }

    /** The decoded transaction status; throws if the status byte is unrecognized. */
    public TransactionStatus status() {
        return TransactionStatus.fromCode(transactionStatusCode);
    }
}
