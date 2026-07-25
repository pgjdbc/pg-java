package org.postgresql.client.protocol.message;

/**
 * Backend {@code BindComplete} ('2'): a {@code Bind} request succeeded. Empty payload.
 */
public record BindComplete() implements BackendMessage {

    private static final BindComplete INSTANCE = new BindComplete();

    public static BindComplete decode() {
        return INSTANCE;
    }
}
