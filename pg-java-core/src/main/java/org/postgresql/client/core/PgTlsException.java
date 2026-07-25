package org.postgresql.client.core;

/**
 * A TLS/transport-security failure: the server refused TLS when required, certificate
 * or hostname validation failed, or a channel-binding downgrade was refused (ADR-0009).
 */
public class PgTlsException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgTlsException(String message) {
        super(message);
    }

    public PgTlsException(String message, Throwable cause) {
        super(message, cause);
    }
}
