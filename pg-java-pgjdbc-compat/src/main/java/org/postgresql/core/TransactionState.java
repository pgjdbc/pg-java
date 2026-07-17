package org.postgresql.core;

/**
 * pgjdbc's view of a connection's transaction status, as reported by the backend's {@code ReadyForQuery}
 * (N4.3). Ported code reads it via {@link BaseConnection#getTransactionState()}.
 */
public enum TransactionState {
    /** Not in a transaction block ({@code 'I'}). */
    IDLE,
    /** In a transaction block ({@code 'T'}). */
    OPEN,
    /** In a failed transaction block: commands are rejected until rollback ({@code 'E'}). */
    FAILED
}
