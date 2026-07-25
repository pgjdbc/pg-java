package org.postgresql.client.core;

/**
 * A server error whose SQLSTATE class has no more specific subtype in this hierarchy.
 * Always carries the server message fields.
 */
public class PgServerException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgServerException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
