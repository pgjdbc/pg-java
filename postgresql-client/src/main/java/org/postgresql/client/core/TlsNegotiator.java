package org.postgresql.client.core;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.transport.SocketTransport;
import org.postgresql.client.core.transport.TlsTransport;
import org.postgresql.client.core.transport.Transport;
import org.postgresql.client.protocol.ProtocolEncoder;
import org.postgresql.client.protocol.message.SSLRequest;

/**
 * Performs the PostgreSQL {@code SSLRequest} exchange and, if the server agrees, upgrades
 * the connection to TLS (ADR-0009).
 *
 * <p>The frontend sends the 8-byte {@code SSLRequest}; the server replies with a single
 * byte: {@code 'S'} (willing to negotiate TLS), {@code 'N'} (unwilling, continue in
 * plaintext), or {@code 'E'} (an error, which a pre-TLS server too old to recognize the
 * request may return). On {@code 'S'} the plaintext socket is wrapped in TLS in place.
 */
final class TlsNegotiator {

    private static final byte SSL_YES = 'S';
    private static final byte SSL_NO = 'N';
    private static final byte SSL_ERROR = 'E';

    private TlsNegotiator() {}

    /**
     * Sends {@code SSLRequest} over the plaintext transport and, on agreement, returns the
     * upgraded TLS transport. Returns {@code null} if the server declines ({@code 'N'}); the
     * caller may then continue in plaintext or fail, depending on {@link SslMode}.
     */
    static @Nullable Transport negotiate(SocketTransport plain, PgConnectionConfig config, String host, int port) {
        plain.write(ProtocolEncoder.encode(SSLRequest.instance()));
        plain.flush();

        byte response = readResponseByte(plain);
        return switch (response) {
            case SSL_YES -> upgrade(plain, config, host, port);
            case SSL_NO -> null;
            case SSL_ERROR ->
                throw new PgTlsException(
                        "server returned an error to SSLRequest (it is likely too old to support TLS)");
            default ->
                throw new PgTlsException(
                        "unexpected SSLRequest response byte from server: 0x" + Integer.toHexString(response & 0xFF));
        };
    }

    /** Builds the TLS context for {@code config} and upgrades the socket in place. */
    static Transport upgrade(SocketTransport plain, PgConnectionConfig config, String host, int port) {
        SSLContext context = TlsContexts.forConfig(config);
        SSLParameters parameters = TlsContexts.parameters(context, config, host);
        SSLSocketFactory factory = config.sslConfig().sslSocketFactory() != null
                ? config.sslConfig().sslSocketFactory()
                : context.getSocketFactory();
        TlsTransport tls = plain.upgradeToTls(factory, parameters, host, port);
        if (config.sslNegotiation() == SslNegotiation.DIRECT) {
            requirePostgresqlAlpn(tls, host, port);
        }
        return tls;
    }

    /**
     * Direct TLS has no SSLRequest exchange, so the ALPN result is the only sign that the peer
     * agreed to speak the PostgreSQL protocol on this connection rather than some other TLS
     * service on the same port. Offering the protocol is not enough; libpq also fails closed when
     * the server did not select it.
     */
    private static void requirePostgresqlAlpn(TlsTransport tls, String host, int port) {
        String selected = tls.sslSocket().getApplicationProtocol();
        if (!TlsContexts.PG_ALPN_PROTOCOL.equals(selected)) {
            tls.close();
            throw new PgTlsException("direct TLS connection to " + host + ":" + port
                    + " was established without the server selecting the postgresql ALPN protocol");
        }
    }

    private static byte readResponseByte(SocketTransport plain) {
        byte[] one = new byte[1];
        int n = plain.read(one, 0, 1);
        if (n < 0) {
            throw new PgConnectionException("server closed the connection during SSL negotiation");
        }
        return one[0];
    }
}
