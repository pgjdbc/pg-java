package org.postgresql.client.core;

import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;

/**
 * Builds the {@link SSLContext} and {@link SSLParameters} used to upgrade a connection to
 * TLS, according to the configured {@link SslMode} (ADR-0009).
 *
 * <p>For the encrypt-only modes ({@code require}, and the {@code prefer}/{@code allow}
 * fallbacks) the certificate is not validated, matching libpq: encryption is obtained but
 * trust is not asserted. The validating modes ({@code verify-ca}, {@code verify-full})
 * validate the server certificate chain against the platform trust store; {@code verify-full}
 * additionally checks the hostname via HTTPS-style endpoint identification (set in
 * {@link #parameters}). {@code ssl=true} maps to {@code verify-full} at the parse boundary.
 */
final class TlsContexts {

    /**
     * The ALPN protocol identifier PostgreSQL registers for its wire protocol. Direct TLS
     * negotiation (PG17+, {@code sslnegotiation=direct}) requires the client to advertise it;
     * a server accepting a direct connection that sees no {@code postgresql} ALPN protocol
     * drops the connection rather than speaking the protocol over an unconfirmed channel.
     */
    private static final String PG_ALPN_PROTOCOL = "postgresql";

    private TlsContexts() {}

    /** Builds the {@link SSLContext} for the configured {@link SslMode} and trust material. */
    static SSLContext forConfig(PgConnectionConfig config) {
        SslConfig ssl = config.sslConfig();
        if (ssl.sslContext() != null) {
            return ssl.sslContext();
        }
        KeyManager[] keyManagers = SslMaterials.keyManagers(ssl);
        TrustManager[] trustManagers = trustManagers(config.sslMode(), ssl);
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keyManagers, trustManagers, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new PgTlsException("failed to initialize the TLS context", e);
        }
    }

    /**
     * The trust managers for a mode: encrypt-only modes do not validate; verify modes use a
     * configured CA file (with optional CRL) when present, or the platform store ({@code null}).
     */
    private static TrustManager @Nullable [] trustManagers(SslMode mode, SslConfig ssl) {
        if (!mode.verifiesCertificate()) {
            return new TrustManager[] {INSECURE_TRUST_MANAGER};
        }
        if (ssl.rootCertFile() == null && ssl.crlFile() == null) {
            return null; // platform default trust store
        }
        return SslMaterials.verifyingTrustManagers(ssl);
    }

    /**
     * The SSL parameters to apply for {@code host}: server-name indication for the TLS
     * handshake, and HTTPS-style endpoint identification when the mode verifies the hostname.
     */
    static SSLParameters parameters(SSLContext context, PgConnectionConfig config, String host) {
        SslConfig ssl = config.sslConfig();
        SSLParameters parameters = context.getDefaultSSLParameters();
        if (ssl.sni() && host != null && !host.isEmpty() && !isLiteralAddress(host)) {
            parameters.setServerNames(List.of(new SNIHostName(host)));
        }
        if (config.sslMode().verifiesHostname()) {
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
        }
        String[] protocols = SslMaterials.protocols(context, ssl.minProtocolVersion(), ssl.maxProtocolVersion());
        if (protocols != null) {
            parameters.setProtocols(protocols);
        }
        if (config.sslNegotiation() == SslNegotiation.DIRECT) {
            // PG17+ direct TLS requires the postgresql ALPN protocol; without it the server
            // closes the connection right after the handshake (ADR-0009, ADR-0003).
            parameters.setApplicationProtocols(new String[] {PG_ALPN_PROTOCOL});
        }
        return parameters;
    }

    private static boolean isLiteralAddress(String host) {
        // IPv6 literals and bare IPv4 must not be sent as an SNI server name.
        if (host.indexOf(':') >= 0) {
            return true;
        }
        // An IPv4 literal is entirely digits and dots. A hostname that merely starts with a digit --
        // 1and1.example.com, 3com.example.com -- is a real name that must still get SNI, so require
        // every character to be a digit or dot rather than just the first (analysis-013 F14).
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if ((c < '0' || c > '9') && c != '.') {
                return false;
            }
        }
        return true;
    }

    private static final X509TrustManager INSECURE_TRUST_MANAGER = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // encrypt-only: do not validate
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // encrypt-only: do not validate
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };
}
