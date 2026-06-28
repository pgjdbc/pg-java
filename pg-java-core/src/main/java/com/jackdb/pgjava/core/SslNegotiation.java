package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * How TLS is initiated on the connection (ADR-0009).
 *
 * <ul>
 *   <li>{@link #POSTGRES} (default) sends the {@code SSLRequest} and upgrades only if the
 *       server agrees, the historical PostgreSQL negotiation.
 *   <li>{@link #DIRECT} starts the TLS handshake immediately, skipping the {@code SSLRequest}
 *       round trip. Supported by PG17+ servers and permitted only with {@code sslmode=require}
 *       or stronger, since there is no plaintext fallback.
 * </ul>
 */
public enum SslNegotiation {
    POSTGRES,
    DIRECT;

    /** Parses a {@code sslnegotiation} value ({@code postgres} or {@code direct}). */
    public static SslNegotiation fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("sslnegotiation is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "postgres" -> POSTGRES;
            case "direct" -> DIRECT;
            default ->
                throw new PgConfigurationException(
                        "invalid sslnegotiation: " + value + " (expected postgres or direct)");
        };
    }
}
