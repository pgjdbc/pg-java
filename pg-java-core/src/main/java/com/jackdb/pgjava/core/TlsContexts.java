package com.jackdb.pgjava.core;

import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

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

    private TlsContexts() {}

    /** Builds the {@link SSLContext} for the configured {@link SslMode}. */
    static SSLContext forConfig(PgConnectionConfig config) {
        SslMode mode = config.sslMode();
        return mode.verifiesCertificate() ? verifyingContext() : encryptOnlyContext();
    }

    /**
     * The SSL parameters to apply for {@code host}: server-name indication for the TLS
     * handshake, and HTTPS-style endpoint identification when the mode verifies the hostname.
     */
    static SSLParameters parameters(SSLContext context, PgConnectionConfig config, String host) {
        SSLParameters parameters = context.getDefaultSSLParameters();
        if (host != null && !host.isEmpty() && !isLiteralAddress(host)) {
            parameters.setServerNames(List.of(new SNIHostName(host)));
        }
        if (config.sslMode().verifiesHostname()) {
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
        }
        return parameters;
    }

    /** An SSL context that encrypts but performs no certificate validation. */
    private static SSLContext encryptOnlyContext() {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {INSECURE_TRUST_MANAGER}, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new PgTlsException("failed to initialize the TLS context", e);
        }
    }

    /**
     * An SSL context that validates the server certificate chain against the platform trust
     * store (null trust managers select the JDK default). Hostname verification, when
     * required, is applied separately via the endpoint identification algorithm.
     */
    private static SSLContext verifyingContext() {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, null, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new PgTlsException("failed to initialize the TLS context", e);
        }
    }

    private static boolean isLiteralAddress(String host) {
        // IPv6 literals and bare IPv4 must not be sent as an SNI server name.
        if (host.indexOf(':') >= 0) {
            return true;
        }
        char first = host.charAt(0);
        return first >= '0' && first <= '9';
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
