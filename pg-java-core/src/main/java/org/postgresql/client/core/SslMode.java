package org.postgresql.client.core;

/**
 * The {@code sslmode} spectrum (ADR-0009), from no encryption to full certificate and
 * hostname verification.
 */
public enum SslMode {
    DISABLE,
    ALLOW,
    PREFER,
    REQUIRE,
    VERIFY_CA,
    VERIFY_FULL;

    /** Whether TLS must be used (the connection fails if it cannot be established). */
    public boolean requiresEncryption() {
        return this == REQUIRE || this == VERIFY_CA || this == VERIFY_FULL;
    }

    /** Whether the server certificate must be validated against a trust store. */
    public boolean verifiesCertificate() {
        return this == VERIFY_CA || this == VERIFY_FULL;
    }

    /** Whether the server hostname must match the certificate. */
    public boolean verifiesHostname() {
        return this == VERIFY_FULL;
    }

    /** Parses an {@code sslmode} value (for example {@code verify-full}). */
    public static SslMode fromString(String value) {
        return ConfigValues.parse("sslmode", value, null, v -> switch (v) {
            case "disable" -> DISABLE;
            case "allow" -> ALLOW;
            case "prefer" -> PREFER;
            case "require" -> REQUIRE;
            case "verify-ca" -> VERIFY_CA;
            case "verify-full" -> VERIFY_FULL;
            default -> null;
        });
    }
}
