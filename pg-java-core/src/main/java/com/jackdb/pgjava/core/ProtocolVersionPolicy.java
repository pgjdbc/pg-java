package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.ProtocolConstants;

/**
 * The protocol-version request policy (ADR-0004).
 *
 * <ul>
 *   <li>{@link #V3_0} is the default, for maximum compatibility with old servers and
 *       protocol-aware middleware.
 *   <li>{@link #V3_2} requests protocol 3.2 directly, for known PG18+ deployments.
 *   <li>{@link #LATEST} requests 3.2 and accepts a {@code NegotiateProtocolVersion}
 *       fallback to an older version.
 * </ul>
 */
public enum ProtocolVersionPolicy {
    V3_0(ProtocolConstants.PROTOCOL_3_0, false),
    V3_2(ProtocolConstants.PROTOCOL_3_2, false),
    LATEST(ProtocolConstants.PROTOCOL_3_2, true);

    private final int requestedVersionCode;
    private final boolean allowsNegotiationFallback;

    ProtocolVersionPolicy(int requestedVersionCode, boolean allowsNegotiationFallback) {
        this.requestedVersionCode = requestedVersionCode;
        this.allowsNegotiationFallback = allowsNegotiationFallback;
    }

    /** The protocol version code to put in the StartupMessage. */
    public int requestedVersionCode() {
        return requestedVersionCode;
    }

    /** Whether a server {@code NegotiateProtocolVersion} downgrade is accepted rather than fatal. */
    public boolean allowsNegotiationFallback() {
        return allowsNegotiationFallback;
    }

    /** Parses a {@code protocolVersion} setting value ({@code 3.0}, {@code 3.2}, {@code latest}). */
    public static ProtocolVersionPolicy fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("protocolVersion is null");
        }
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "3.0" -> V3_0;
            case "3.2" -> V3_2;
            case "latest" -> LATEST;
            default ->
                throw new PgConfigurationException(
                        "invalid protocolVersion: " + value + " (expected 3.0, 3.2, or latest)");
        };
    }
}
