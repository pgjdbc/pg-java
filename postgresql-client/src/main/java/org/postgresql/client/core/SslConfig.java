package org.postgresql.client.core;

import java.nio.file.Path;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import org.postgresql.client.core.internal.Redaction;

/**
 * The TLS trust material and tuning that backs an {@link SslMode} (ADR-0009): where trust
 * is rooted, the client certificate and key for mutual TLS, revocation, SNI, the allowed
 * TLS protocol versions, and escape hatches for a fully custom {@link SSLContext} or
 * {@link SSLSocketFactory}.
 *
 * <p>Immutable; built via {@link #builder()}. {@link #defaults()} trusts the platform store,
 * enables SNI, and leaves protocol versions to the JDK. Secrets ({@link #keyPassword()}) are
 * never revealed by {@link #toString()} (ADR-0010).
 */
public final class SslConfig {

    private static final SslConfig DEFAULTS = builder().build();

    private final Path rootCertFile;
    private final Path certFile;
    private final Path keyFile;
    private final Secret keyPassword;
    private final Path crlFile;
    private final boolean sni;
    private final String minProtocolVersion;
    private final String maxProtocolVersion;
    private final SSLContext sslContext;
    private final SSLSocketFactory sslSocketFactory;

    private SslConfig(Builder builder) {
        this.rootCertFile = builder.rootCertFile;
        this.certFile = builder.certFile;
        this.keyFile = builder.keyFile;
        this.keyPassword = builder.keyPassword;
        this.crlFile = builder.crlFile;
        this.sni = builder.sni;
        this.minProtocolVersion = builder.minProtocolVersion;
        this.maxProtocolVersion = builder.maxProtocolVersion;
        this.sslContext = builder.sslContext;
        this.sslSocketFactory = builder.sslSocketFactory;
    }

    public static SslConfig defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** A custom CA certificate file (PEM or DER); null trusts the platform store. */
    public Path rootCertFile() {
        return rootCertFile;
    }

    /** The client certificate (chain) for mutual TLS, or null. */
    public Path certFile() {
        return certFile;
    }

    /** The client private key (PKCS#8, PEM or DER) for mutual TLS, or null. */
    public Path keyFile() {
        return keyFile;
    }

    /** The passphrase protecting an encrypted client key, or null. */
    public Secret keyPassword() {
        return keyPassword;
    }

    /** A certificate revocation list to enforce, or null. */
    public Path crlFile() {
        return crlFile;
    }

    /** Whether to send the server name (SNI) in the TLS handshake (default true). */
    public boolean sni() {
        return sni;
    }

    /** The minimum allowed TLS protocol (for example {@code TLSv1.2}), or null for the JDK default. */
    public String minProtocolVersion() {
        return minProtocolVersion;
    }

    /** The maximum allowed TLS protocol, or null for the JDK default. */
    public String maxProtocolVersion() {
        return maxProtocolVersion;
    }

    /** A fully custom {@link SSLContext} that bypasses the per-mode context building, or null. */
    public SSLContext sslContext() {
        return sslContext;
    }

    /** A fully custom {@link SSLSocketFactory} used in place of the context's factory, or null. */
    public SSLSocketFactory sslSocketFactory() {
        return sslSocketFactory;
    }

    @Override
    public String toString() {
        return "SslConfig{rootCertFile=" + rootCertFile
                + ", certFile=" + certFile
                + ", keyFile=" + keyFile
                + ", keyPassword=" + (keyPassword != null ? Redaction.REDACTED : "null")
                + ", crlFile=" + crlFile
                + ", sni=" + sni
                + ", minProtocolVersion=" + minProtocolVersion
                + ", maxProtocolVersion=" + maxProtocolVersion
                + ", sslContext=" + (sslContext != null ? "custom" : "null")
                + ", sslSocketFactory=" + (sslSocketFactory != null ? "custom" : "null")
                + "}";
    }

    /** Mutable builder for {@link SslConfig}. */
    public static final class Builder {

        private Path rootCertFile;
        private Path certFile;
        private Path keyFile;
        private Secret keyPassword;
        private Path crlFile;
        private boolean sni = true;
        private String minProtocolVersion;
        private String maxProtocolVersion;
        private SSLContext sslContext;
        private SSLSocketFactory sslSocketFactory;

        private Builder() {}

        public Builder rootCertFile(Path rootCertFile) {
            this.rootCertFile = rootCertFile;
            return this;
        }

        public Builder certFile(Path certFile) {
            this.certFile = certFile;
            return this;
        }

        public Builder keyFile(Path keyFile) {
            this.keyFile = keyFile;
            return this;
        }

        public Builder keyPassword(Secret keyPassword) {
            this.keyPassword = keyPassword;
            return this;
        }

        public Builder crlFile(Path crlFile) {
            this.crlFile = crlFile;
            return this;
        }

        public Builder sni(boolean sni) {
            this.sni = sni;
            return this;
        }

        public Builder minProtocolVersion(String minProtocolVersion) {
            this.minProtocolVersion = minProtocolVersion;
            return this;
        }

        public Builder maxProtocolVersion(String maxProtocolVersion) {
            this.maxProtocolVersion = maxProtocolVersion;
            return this;
        }

        public Builder sslContext(SSLContext sslContext) {
            this.sslContext = sslContext;
            return this;
        }

        public Builder sslSocketFactory(SSLSocketFactory sslSocketFactory) {
            this.sslSocketFactory = sslSocketFactory;
            return this;
        }

        public SslConfig build() {
            return new SslConfig(this);
        }
    }
}
