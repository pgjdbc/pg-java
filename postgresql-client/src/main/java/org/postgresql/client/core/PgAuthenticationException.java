package org.postgresql.client.core;

/**
 * Authentication failed, the requested authentication mechanism is unsupported, or the
 * server reported a SQLSTATE class 28 (invalid authorization specification).
 */
public class PgAuthenticationException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgAuthenticationException(String message) {
        super(message);
    }

    public PgAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }

    public PgAuthenticationException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
