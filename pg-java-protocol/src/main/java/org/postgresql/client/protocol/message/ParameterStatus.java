package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code ParameterStatus} ('S'): a run-time parameter report, sent during
 * startup and whenever a reported setting changes (for example {@code client_encoding},
 * {@code TimeZone}, {@code server_version}). Two C strings: the name and the value.
 */
public record ParameterStatus(String name, String value) implements BackendMessage {

    public static ParameterStatus decode(PgReadBuffer payload) {
        String name = payload.readCString();
        String value = payload.readCString();
        return new ParameterStatus(name, value);
    }
}
