package org.postgresql.client.core;

import org.postgresql.client.protocol.ProtocolConstants;

/**
 * The version-dependent feature set for a connection, derived from the server version
 * and the negotiated protocol version (ADR-0004). Features check this set instead of
 * scattering version comparisons through the code.
 *
 * @param serverVersion the connected server's version
 * @param negotiatedProtocolVersion the protocol version actually in use after startup
 */
public record Capabilities(ServerVersion serverVersion, int negotiatedProtocolVersion) {

    /** The 64-bit large-object fastpath ({@code lo_lseek64}/{@code lo_tell64}/{@code lo_truncate64}), PG9.3+. */
    public boolean supportsLargeObject64() {
        return serverVersion.atLeast(9, 3);
    }

    /** SCRAM (SASL) authentication, PG10+. */
    public boolean supportsScram() {
        return serverVersion.atLeastMajor(10);
    }

    /** Multirange types, PG14+. */
    public boolean supportsMultirange() {
        return serverVersion.atLeastMajor(14);
    }

    /** Numeric {@code Infinity}/{@code -Infinity}, PG14+. */
    public boolean supportsNumericInfinity() {
        return serverVersion.atLeastMajor(14);
    }

    /** The {@code MERGE} command tag, PG15+. */
    public boolean supportsMergeCommandTag() {
        return serverVersion.atLeastMajor(15);
    }

    /** Direct TLS negotiation ({@code sslnegotiation=direct}), PG17+. */
    public boolean supportsDirectSslNegotiation() {
        return serverVersion.atLeastMajor(17);
    }

    /** Protocol 3.2 features (variable-length cancel keys, etc.), in use when negotiated. */
    public boolean supportsProtocol32() {
        return negotiatedProtocolVersion >= ProtocolConstants.PROTOCOL_3_2;
    }
}
