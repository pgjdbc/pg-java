package org.postgresql.client.core;

/**
 * A client-side timeout elapsed: a connect, login, query, or socket read timeout
 * (distinct from the server's own {@code statement_timeout}). See ADR-0004 / Phase 14.
 */
public class PgTimeoutException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgTimeoutException(String message) {
        super(message);
    }

    public PgTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
