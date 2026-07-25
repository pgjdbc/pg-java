package org.postgresql.client.protocol.message;

/**
 * Backend {@code ParseComplete} ('1'): a {@code Parse} request succeeded. Empty payload.
 */
public record ParseComplete() implements BackendMessage {

    private static final ParseComplete INSTANCE = new ParseComplete();

    public static ParseComplete decode() {
        return INSTANCE;
    }
}
