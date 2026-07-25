package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code ReadyForQuery} ('Z'): the server is ready for a new query and
 * reports the current transaction status as a single byte.
 *
 * <p>The raw status byte is retained as-is; {@link #status()} interprets it (and
 * raises on an unrecognized value), keeping decoding itself non-failing.
 */
public record ReadyForQuery(byte transactionStatusCode) implements BackendMessage {

    // Every query ends with a ReadyForQuery, but the status byte has only three valid values, so
    // intern one instance per status and hand those back from decode instead of allocating a record
    // per query (task 9). An unrecognized byte still allocates; status() surfaces it lazily.
    private static final ReadyForQuery IDLE = new ReadyForQuery(ProtocolConstants.TX_STATUS_IDLE);
    private static final ReadyForQuery IN_TRANSACTION = new ReadyForQuery(ProtocolConstants.TX_STATUS_IN_TRANSACTION);
    private static final ReadyForQuery FAILED = new ReadyForQuery(ProtocolConstants.TX_STATUS_FAILED);

    public static ReadyForQuery decode(PgReadBuffer payload) {
        return of(payload.readByte());
    }

    /** Returns the interned instance for a known status byte, else a fresh one. */
    public static ReadyForQuery of(byte transactionStatusCode) {
        return switch (transactionStatusCode) {
            case ProtocolConstants.TX_STATUS_IDLE -> IDLE;
            case ProtocolConstants.TX_STATUS_IN_TRANSACTION -> IN_TRANSACTION;
            case ProtocolConstants.TX_STATUS_FAILED -> FAILED;
            default -> new ReadyForQuery(transactionStatusCode);
        };
    }

    /** The decoded transaction status; throws if the status byte is unrecognized. */
    public TransactionStatus status() {
        return TransactionStatus.fromCode(transactionStatusCode);
    }
}
