package org.postgresql.client.core;

import java.nio.file.Path;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;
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

    private final @Nullable Path rootCertFile;
    private final @Nullable Path certFile;
    private final @Nullable Path keyFile;
    private final @Nullable Secret keyPassword;
    private final @Nullable Path crlFile;
    private final boolean sni;
    private final @Nullable String minProtocolVersion;
    private final @Nullable String maxProtocolVersion;
    private final @Nullable SSLContext sslContext;
    private final @Nullable SSLSocketFactory sslSocketFactory;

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
    public @Nullable Path rootCertFile() {
        return rootCertFile;
    }

    /** The client certificate (chain) for mutual TLS, or null. */
    public @Nullable Path certFile() {
        return certFile;
    }

    /** The client private key (PKCS#8, PEM or DER) for mutual TLS, or null. */
    public @Nullable Path keyFile() {
        return keyFile;
    }

    /** The passphrase protecting an encrypted client key, or null. */
    public @Nullable Secret keyPassword() {
        return keyPassword;
    }

    /** A certificate revocation list to enforce, or null. */
    public @Nullable Path crlFile() {
        return crlFile;
    }

    /** Whether to send the server name (SNI) in the TLS handshake (default true). */
    public boolean sni() {
        return sni;
    }

    /** The minimum allowed TLS protocol (for example {@code TLSv1.2}), or null for the JDK default. */
    public @Nullable String minProtocolVersion() {
        return minProtocolVersion;
    }

    /** The maximum allowed TLS protocol, or null for the JDK default. */
    public @Nullable String maxProtocolVersion() {
        return maxProtocolVersion;
    }

    /** A fully custom {@link SSLContext} that bypasses the per-mode context building, or null. */
    public @Nullable SSLContext sslContext() {
        return sslContext;
    }

    /** A fully custom {@link SSLSocketFactory} used in place of the context's factory, or null. */
    public @Nullable SSLSocketFactory sslSocketFactory() {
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

        private @Nullable Path rootCertFile;
        private @Nullable Path certFile;
        private @Nullable Path keyFile;
        private @Nullable Secret keyPassword;
        private @Nullable Path crlFile;
        private boolean sni = true;
        private @Nullable String minProtocolVersion;
        private @Nullable String maxProtocolVersion;
        private @Nullable SSLContext sslContext;
        private @Nullable SSLSocketFactory sslSocketFactory;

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
