package org.postgresql.client.core.transport;

import java.io.IOException;
import java.net.Socket;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.PgTimeoutException;
import org.postgresql.client.core.PgTlsException;

/**
 * A blocking {@link Transport} over an {@link SSLSocket}, layered on top of an already
 * connected plaintext socket after the {@code SSLRequest} exchange (ADR-0009).
 *
 * <p>{@link #upgrade} wraps the plaintext socket in an {@code SSLSocket} from the supplied
 * factory, applies the negotiated {@link SSLParameters} (SNI, endpoint identification,
 * protocol versions), and drives the TLS handshake. A handshake or validation failure is
 * reported as a {@link PgTlsException}. Reads/writes mirror the plaintext socket transport:
 * read timeouts map to {@link PgTimeoutException}, writes are guarded by a
 * {@link ReentrantLock} so a virtual thread is never pinned across I/O (ADR-0001).
 */
@Experimental
public final class TlsTransport extends StreamTransport {

    private final SSLSocket socket;

    // The driver batches a whole frame batch per flush, so a BufferedOutputStream only adds a copy and
    // a synchronized (pinning) write/flush; write straight to the SSLSocket stream (which frames TLS
    // records itself) under the write lock instead.
    private TlsTransport(SSLSocket socket) throws IOException {
        super(socket.getInputStream(), socket.getOutputStream());
        this.socket = socket;
    }

    /**
     * Layers TLS over an already connected {@code plain} socket and completes the handshake,
     * returning the encrypted transport. {@code autoClose} is on, so closing the TLS socket
     * closes the underlying socket too.
     *
     * @param plain the connected plaintext socket to wrap
     * @param factory the SSL socket factory derived from the negotiated {@code SSLContext}
     * @param parameters the SSL parameters to apply, or {@code null} for the factory defaults
     * @param host the peer host (for SNI and certificate hostname verification)
     * @param port the peer port
     */
    public static TlsTransport upgrade(
            Socket plain, SSLSocketFactory factory, SSLParameters parameters, String host, int port) {
        SSLSocket sslSocket;
        try {
            sslSocket = (SSLSocket) factory.createSocket(plain, host, port, true);
            sslSocket.setUseClientMode(true);
            if (parameters != null) {
                sslSocket.setSSLParameters(parameters);
            }
            sslSocket.startHandshake();
            return new TlsTransport(sslSocket);
        } catch (IOException e) {
            throw new PgTlsException("TLS handshake with " + host + ":" + port + " failed: " + e.getMessage(), e);
        }
    }

    /** The negotiated TLS socket, for inspecting the session (channel binding, peer certs). */
    public SSLSocket sslSocket() {
        return socket;
    }

    /**
     * The server's leaf X.509 certificate from the negotiated session, or {@code null} if the
     * peer presented none (for example an anonymous cipher suite). The core layer derives the
     * {@code tls-server-end-point} channel binding (RFC 5929) from it for SCRAM-PLUS (Phase 8).
     */
    public @Nullable X509Certificate peerCertificate() {
        try {
            Certificate[] peer = socket.getSession().getPeerCertificates();
            if (peer.length == 0 || !(peer[0] instanceof X509Certificate leaf)) {
                return null;
            }
            return leaf;
        } catch (SSLPeerUnverifiedException e) {
            return null;
        }
    }

    @Override
    public void setReadTimeout(@Nullable Duration timeout) {
        try {
            socket.setSoTimeout(timeout == null ? 0 : toMillis(timeout));
        } catch (IOException e) {
            throw new PgConnectionException("failed to set socket read timeout", e);
        }
    }

    @Override
    public boolean isOpen() {
        return !closed && !socket.isClosed();
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // best effort
        }
    }
}
