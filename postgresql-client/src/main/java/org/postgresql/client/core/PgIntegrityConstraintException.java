package org.postgresql.client.core;

/**
 * The server reported a SQLSTATE class 23 (integrity constraint violation), such as a
 * unique, foreign-key, not-null, or check constraint failure.
 */
public class PgIntegrityConstraintException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgIntegrityConstraintException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
