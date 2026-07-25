package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.ProtocolException;

/**
 * The transaction status carried by a {@code ReadyForQuery} message.
 */
public enum TransactionStatus {

    /** Not in a transaction block ('I'). */
    IDLE(ProtocolConstants.TX_STATUS_IDLE),

    /** In a transaction block ('T'). */
    IN_TRANSACTION(ProtocolConstants.TX_STATUS_IN_TRANSACTION),

    /** In a failed transaction block: commands are rejected until rollback ('E'). */
    FAILED(ProtocolConstants.TX_STATUS_FAILED);

    private final byte code;

    TransactionStatus(byte code) {
        this.code = code;
    }

    public byte code() {
        return code;
    }

    /** Maps a status byte to its enum, raising {@link ProtocolException} on an unknown code. */
    public static TransactionStatus fromCode(byte code) {
        return switch (code) {
            case ProtocolConstants.TX_STATUS_IDLE -> IDLE;
            case ProtocolConstants.TX_STATUS_IN_TRANSACTION -> IN_TRANSACTION;
            case ProtocolConstants.TX_STATUS_FAILED -> FAILED;
            default -> throw new ProtocolException("unknown transaction status: " + (char) code);
        };
    }
}
