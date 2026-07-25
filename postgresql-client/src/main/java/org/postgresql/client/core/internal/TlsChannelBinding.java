package org.postgresql.client.core.internal;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import org.postgresql.client.core.PgTlsException;

/**
 * Computes the {@code tls-server-end-point} channel-binding value (RFC 5929) from the
 * server certificate, for SCRAM-SHA-256-PLUS in Phase 8 (ADR-0009).
 *
 * <p>The binding is the hash of the DER-encoded server certificate. The hash algorithm is
 * the one named by the certificate's signature algorithm, except that the weak {@code MD5}
 * and {@code SHA-1} are upgraded to {@code SHA-256} (RFC 5929 section 4.1).
 */
public final class TlsChannelBinding {

    private TlsChannelBinding() {}

    /** The {@code tls-server-end-point} value for {@code certificate}. */
    static byte[] tlsServerEndPoint(X509Certificate certificate) {
        String hashAlgorithm = hashAlgorithmFor(certificate.getSigAlgName());
        try {
            MessageDigest digest = MessageDigest.getInstance(hashAlgorithm);
            return digest.digest(certificate.getEncoded());
        } catch (NoSuchAlgorithmException | CertificateEncodingException e) {
            throw new PgTlsException("failed to compute tls-server-end-point channel binding", e);
        }
    }

    /**
     * Maps a certificate signature algorithm (for example {@code SHA256withRSA}) to the
     * digest used for channel binding, upgrading MD5/SHA-1 to SHA-256.
     */
    private static String hashAlgorithmFor(String signatureAlgorithm) {
        String name = signatureAlgorithm.toUpperCase(Locale.ROOT);
        int with = name.indexOf("WITH");
        String hash = with > 0 ? name.substring(0, with) : name;
        return switch (hash) {
            case "MD5", "SHA1", "SHA-1" -> "SHA-256";
            case "SHA224", "SHA-224" -> "SHA-224";
            case "SHA256", "SHA-256" -> "SHA-256";
            case "SHA384", "SHA-384" -> "SHA-384";
            case "SHA512", "SHA-512" -> "SHA-512";
            // Unknown or OID-named signature: default to SHA-256 (RFC 5929 fallback).
            default -> "SHA-256";
        };
    }
}
