package org.postgresql.client.protocol.message;

/**
 * Backend {@code EmptyQueryResponse} ('I'): the response to an empty query string
 * (it replaces {@code CommandComplete} for that case). Empty payload.
 */
public record EmptyQueryResponse() implements BackendMessage {

    private static final EmptyQueryResponse INSTANCE = new EmptyQueryResponse();

    public static EmptyQueryResponse decode() {
        return INSTANCE;
    }
}
