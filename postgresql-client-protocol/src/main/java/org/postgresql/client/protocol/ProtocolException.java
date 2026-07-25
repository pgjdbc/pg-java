package org.postgresql.client.protocol;

/**
 * Signals that the wire-protocol layer encountered malformed or truncated data,
 * or was driven in a way that violates protocol framing (for example, reading
 * past the end of a message body).
 *
 * <p>This is the protocol module's own error type. It is unchecked because the
 * protocol layer is sans-I/O (ADR-0001) and its callers in {@code postgresql-client}
 * translate it into the public exception tree (ADR-0007). The protocol module
 * itself stays dependency-free (ADR-0002) and therefore does not reference the
 * core exception hierarchy.
 */
public class ProtocolException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
