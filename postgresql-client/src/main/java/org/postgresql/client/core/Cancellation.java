package org.postgresql.client.core;

import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.transport.SocketTransport;
import org.postgresql.client.core.transport.Transport;
import org.postgresql.client.core.transport.UnixSocketTransport;
import org.postgresql.client.protocol.ProtocolEncoder;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.CancelRequest;

/**
 * Sends an out-of-band {@code CancelRequest} on a fresh side connection (ADR-0004). The request
 * carries the target backend's process ID and the secret key from its {@code BackendKeyData},
 * written as raw bytes so it is valid whatever produced the key (a fixed 4-byte 3.0 secret, a
 * variable-length 3.2 secret, or an opaque middleware key); the bytes are never reinterpreted.
 *
 * <p>The server sends no reply and closes the connection; the outcome is learned by continuing to
 * read the original connection, which remains authoritative. A failed cancel is non-fatal. The
 * side connection targets the host the connection actually landed on (multi-host failover /
 * load balancing can differ from the configured first host, analysis-004 F7).
 *
 * <p>When the connection being cancelled is on TLS the side connection also negotiates TLS before
 * sending the request, using the same {@link SslNegotiation} and TLS material (A7-F5): a
 * TLS-terminating proxy or a server that only accepts encrypted connections would otherwise drop a
 * plaintext cancel and let the runaway query run to completion. A local Unix-socket connection sends
 * the request in the clear, as it never uses TLS.
 */
final class Cancellation {

    private Cancellation() {}

    static void cancel(HostAndPort host, PgConnectionConfig config, BackendKeyData key, boolean useTls) {
        if (key == null) {
            throw new PgException("the server sent no cancellation key; this query cannot be cancelled");
        }
        Transport transport = openSideConnection(host, config, useTls);
        try {
            transport.write(ProtocolEncoder.encode(new CancelRequest(key.processId(), key.secretKey())));
            transport.flush();
        } finally {
            transport.close();
        }
    }

    private static Transport openSideConnection(HostAndPort host, PgConnectionConfig config, boolean useTls) {
        // Use the cancel timeout for both connect and read; fall back to the connect timeout.
        java.time.Duration timeout = config.cancelTimeout() != null ? config.cancelTimeout() : config.connectTimeout();
        if (host.host().isEmpty() || host.host().startsWith("/")) {
            // Bound the local connect so a wedged server (full accept backlog) cannot hang the cancel
            // on its virtual thread forever (analysis-013 F5).
            return UnixSocketTransport.connect(
                    UnixSocketTransport.postgresSocketPath(host.host(), host.port()), timeout);
        }
        // The cancel side connection goes through the same socket factory as the main one, so a
        // proxied/unix-socket setup can still cancel queries (pgjdbc behaves the same way).
        SocketTransport plain =
                SocketTransport.connect(host, timeout, timeout, true, false, SocketFactories.create(config));
        if (!useTls) {
            return plain;
        }
        try {
            return negotiateTls(plain, config, host);
        } catch (RuntimeException e) {
            plain.close();
            throw e;
        }
    }

    /**
     * Negotiates TLS on the cancel side connection, mirroring the main connection (which is already
     * on TLS, so the server supports it). Direct negotiation upgrades immediately; the PostgreSQL
     * negotiation sends {@code SSLRequest} first. A decline is unexpected here and fails the cancel.
     */
    private static Transport negotiateTls(SocketTransport plain, PgConnectionConfig config, HostAndPort host) {
        if (config.sslNegotiation() == SslNegotiation.DIRECT) {
            return TlsNegotiator.upgrade(plain, config, host.host(), host.port());
        }
        Transport tls = TlsNegotiator.negotiate(plain, config, host.host(), host.port());
        if (tls == null) {
            throw new PgTlsException("server declined TLS for the cancel request, but the connection is encrypted");
        }
        return tls;
    }
}
