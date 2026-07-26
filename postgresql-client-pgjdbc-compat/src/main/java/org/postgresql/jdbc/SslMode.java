package org.postgresql.jdbc;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.jdbc.SslMode}: the {@code sslmode} spectrum
 * as ported code names it, with the wire spelling on {@link #value}. The driver's own enum is
 * {@code org.postgresql.client.core.SslMode}; this one exists so ported code can write
 * {@code SslMode.REQUIRE.value} without depending on the native package.
 */
public enum SslMode {

    /** Do not use encrypted connections. */
    DISABLE("disable"),

    /** Start with a non-encrypted connection, then try an encrypted one. */
    ALLOW("allow"),

    /** Start with an encrypted connection, falling back to non-encrypted. The default. */
    PREFER("prefer"),

    /** Require encryption, without validating the server certificate. */
    REQUIRE("require"),

    /** Require encryption and a server certificate signed by a trusted CA. */
    VERIFY_CA("verify-ca"),

    /** Require encryption, a trusted certificate, and a hostname that matches it. */
    VERIFY_FULL("verify-full");

    /** A defensive copy of {@link #values()}, as pgjdbc exposes it. */
    public static final SslMode[] VALUES = values();

    /** The {@code sslmode} connection-property spelling. */
    public final String value;

    SslMode(String value) {
        this.value = value;
    }

    /** Whether the mode requires encryption (the connection fails if TLS cannot be established). */
    public boolean requireEncryption() {
        return compareTo(REQUIRE) >= 0;
    }

    /** Whether the server certificate must be validated against a trust store. */
    public boolean verifyCertificate() {
        return compareTo(VERIFY_CA) >= 0;
    }

    /** Whether the server hostname must match the certificate. */
    public boolean verifyPeerName() {
        return this == VERIFY_FULL;
    }

    /** The mode with this wire spelling, or null when none matches. */
    public static SslMode of(String value) {
        for (SslMode mode : VALUES) {
            if (mode.value.equals(value)) {
                return mode;
            }
        }
        return null;
    }
}
