package org.postgresql.client.core;

/**
 * A connection could not be established or was lost, or the server reported a SQLSTATE
 * class 08 (connection exception). Covers both client-side connect/refused/EOF failures
 * and server-side connection errors.
 */
public class PgConnectionException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgConnectionException(String message) {
        super(message);
    }

    public PgConnectionException(String message, Throwable cause) {
        super(message, cause);
    }

    public PgConnectionException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
