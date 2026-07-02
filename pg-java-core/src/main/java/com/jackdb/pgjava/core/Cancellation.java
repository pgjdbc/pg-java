package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.transport.SocketTransport;
import com.jackdb.pgjava.core.transport.Transport;
import com.jackdb.pgjava.core.transport.UnixSocketTransport;
import com.jackdb.pgjava.protocol.ProtocolEncoder;
import com.jackdb.pgjava.protocol.message.BackendKeyData;
import com.jackdb.pgjava.protocol.message.CancelRequest;

/**
 * Sends an out-of-band {@code CancelRequest} on a fresh side connection (ADR-0004). The request
 * carries the target backend's process ID and the secret key from its {@code BackendKeyData},
 * written as raw bytes so it is valid whatever produced the key (a fixed 4-byte 3.0 secret, a
 * variable-length 3.2 secret, or an opaque middleware key); the bytes are never reinterpreted.
 *
 * <p>The server sends no reply and closes the connection; the outcome is learned by continuing to
 * read the original connection, which remains authoritative. A failed cancel is non-fatal. The
 * side connection targets the host the connection actually landed on (multi-host failover /
 * load balancing can differ from the configured first host, analysis-004 F7). It is plaintext
 * for now; cancellation over TLS is a refinement.
 */
final class Cancellation {

    private Cancellation() {}

    static void cancel(HostAndPort host, PgConnectionConfig config, BackendKeyData key) {
        if (key == null) {
            throw new PgException("the server sent no cancellation key; this query cannot be cancelled");
        }
        Transport transport = openSideConnection(host, config);
        try {
            transport.write(ProtocolEncoder.encode(new CancelRequest(key.processId(), key.secretKey())));
            transport.flush();
        } finally {
            transport.close();
        }
    }

    private static Transport openSideConnection(HostAndPort host, PgConnectionConfig config) {
        if (host.host().isEmpty() || host.host().startsWith("/")) {
            return UnixSocketTransport.connect(UnixSocketTransport.postgresSocketPath(host.host(), host.port()));
        }
        // Use the cancel timeout for both connect and read; fall back to the connect timeout.
        java.time.Duration timeout = config.cancelTimeout() != null ? config.cancelTimeout() : config.connectTimeout();
        return SocketTransport.connect(host, timeout, timeout, true, false);
    }
}
