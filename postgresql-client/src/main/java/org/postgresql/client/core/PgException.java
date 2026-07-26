package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;

/**
 * The unchecked root of the native API's exception hierarchy (ADR-0007).
 *
 * <p>Unchecked is a deliberate product choice: database operations are failure-heavy
 * and checked exceptions everywhere would be hostile to the API's ergonomics. The
 * typed subtypes (derived from the SQLSTATE class for server errors, and dedicated
 * types for connection/config/TLS/auth/timeout failures) let callers branch without
 * matching on message strings.
 *
 * <p>When the failure came from the server, {@link #serverMessage()} carries the full
 * {@link PgServerMessage} fields and {@link #sqlState()} is a convenience accessor;
 * for client-side failures both are {@code null}.
 */
public class PgException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final @Nullable PgServerMessage serverMessage;

    public PgException(String message) {
        super(message);
        this.serverMessage = null;
    }

    public PgException(String message, @Nullable Throwable cause) {
        super(message, cause);
        this.serverMessage = null;
    }

    public PgException(PgServerMessage serverMessage) {
        super(serverMessage.message());
        this.serverMessage = serverMessage;
    }

    /** The structured server error fields, or {@code null} for a client-side failure. */
    public @Nullable PgServerMessage serverMessage() {
        return serverMessage;
    }

    /** The SQLSTATE code, or {@code null} if this is not a server error. */
    public @Nullable String sqlState() {
        return serverMessage == null ? null : serverMessage.sqlState();
    }
}
