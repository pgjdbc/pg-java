package org.postgresql.client.core;

/**
 * The server reported a SQLSTATE class 40 (transaction rollback), including
 * serialization failures (40001) and deadlocks (40P01) that callers may choose to
 * retry.
 */
public class PgTransactionRollbackException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgTransactionRollbackException(PgServerMessage serverMessage) {
        super(serverMessage);
    }

    /** Whether this is a serialization failure (SQLSTATE 40001), commonly retryable. */
    public boolean isSerializationFailure() {
        return "40001".equals(sqlState());
    }

    /** Whether this is a deadlock detected (SQLSTATE 40P01). */
    public boolean isDeadlock() {
        return "40P01".equals(sqlState());
    }
}
