package org.postgresql.client.protocol.message;

/**
 * Backend {@code CloseComplete} ('3'): a {@code Close} request succeeded. Empty payload.
 */
public record CloseComplete() implements BackendMessage {

    private static final CloseComplete INSTANCE = new CloseComplete();

    public static CloseComplete decode() {
        return INSTANCE;
    }
}
