package org.postgresql.client.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.CRL;
import java.security.cert.CertStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.net.ssl.CertPathTrustManagerParameters;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.LocalFiles;

/**
 * Loads TLS trust material and client key material from the files named by an
 * {@link SslConfig} (ADR-0009): a custom CA file (with optional CRL) for verification, and a
 * client certificate plus PKCS#8 private key for mutual TLS.
 *
 * <p>Certificates and CRLs are read with the platform {@code X.509} factory (PEM or DER).
 * Private keys must be PKCS#8 (PEM {@code BEGIN [ENCRYPTED] PRIVATE KEY} or raw DER); legacy
 * PKCS#1 keys are rejected with a clear message.
 */
final class SslMaterials {

    private static final List<String> TLS_VERSIONS = List.of("TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3");

    /**
     * The floor applied when the caller names no minimum. TLS 1.0 and 1.1 are deprecated (RFC 8996)
     * and a stock JDK already disables them, but that is a JVM-wide policy an operator can relax for
     * some other legacy client in the same process. The driver states its own floor instead of
     * inheriting whatever the JVM was left set to; a caller who genuinely needs an older version
     * still gets it by naming it explicitly.
     */
    private static final String DEFAULT_MIN_VERSION = "TLSv1.2";

    private SslMaterials() {}

    /**
     * Trust managers validating against {@code rootCertFile} (and {@code crlFile} if set).
     *
     * <p>{@code sslcrl} works with or without {@code sslrootcert}: without one, the certificate path
     * is built from the platform trust anchors and the CRL is added as a revocation source, so a
     * deployment that trusts the platform store can still refuse a revoked server certificate. This
     * is deliberately the only revocation mechanism: OCSP is not enabled, because it makes every
     * connection depend on a responder being reachable -- soft-fail assures little, hard-fail turns a
     * responder outage into an outage -- and a deployment that needs revocation almost always has its
     * own CRL rather than a public responder (libpq takes the same position with sslcrl/sslcrldir).
     */
    static TrustManager[] verifyingTrustManagers(SslConfig ssl) {
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            if (ssl.crlFile() == null) {
                tmf.init(trustStoreFrom(requireRootCert(ssl)));
                return tmf.getTrustManagers();
            }
            Path rootCert = ssl.rootCertFile();
            PKIXBuilderParameters pkix = rootCert != null
                    ? new PKIXBuilderParameters(trustStoreFrom(rootCert), new X509CertSelector())
                    : new PKIXBuilderParameters(platformTrustAnchors(), new X509CertSelector());
            pkix.setRevocationEnabled(true);
            pkix.addCertStore(
                    CertStore.getInstance("Collection", new CollectionCertStoreParameters(loadCrls(ssl.crlFile()))));
            tmf.init(new CertPathTrustManagerParameters(pkix));
            return tmf.getTrustManagers();
        } catch (GeneralSecurityException | IOException e) {
            throw new PgTlsException("failed to build the TLS trust managers", e);
        }
    }

    /** The configured CA file; this path is only reached when one is set (see {@code TlsContexts}). */
    private static Path requireRootCert(SslConfig ssl) {
        Path rootCert = ssl.rootCertFile();
        if (rootCert == null) {
            throw new PgConfigurationException("no sslrootcert configured for a verifying trust manager");
        }
        return rootCert;
    }

    /** The platform trust store's anchors, for building a CRL-checked path without a custom CA. */
    private static Set<TrustAnchor> platformTrustAnchors() throws GeneralSecurityException {
        TrustManagerFactory platform = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        platform.init((KeyStore) null); // null selects the platform default trust store
        Set<TrustAnchor> anchors = new LinkedHashSet<>();
        for (TrustManager manager : platform.getTrustManagers()) {
            if (manager instanceof X509TrustManager x509) {
                for (X509Certificate issuer : x509.getAcceptedIssuers()) {
                    anchors.add(new TrustAnchor(issuer, null));
                }
            }
        }
        if (anchors.isEmpty()) {
            throw new PgTlsException("the platform trust store has no trust anchors, so sslcrl has nothing"
                    + " to validate against; set sslrootcert as well");
        }
        return anchors;
    }

    /** Key managers for mutual TLS, or {@code null} when no client certificate is configured. */
    static KeyManager @Nullable [] keyManagers(SslConfig ssl) {
        if (ssl.certFile() == null && ssl.keyFile() == null) {
            return null;
        }
        if (ssl.certFile() == null || ssl.keyFile() == null) {
            throw new PgConfigurationException("mutual TLS requires both sslcert and sslkey");
        }
        // caller-owned alias of the config Secret (KeyStore/KeyManagerFactory clone it); do NOT zero.
        char[] password = ssl.keyPassword() != null ? ssl.keyPassword().chars() : new char[0];
        try {
            Certificate[] chain = loadCertificateChain(ssl.certFile());
            PrivateKey key = loadPrivateKey(ssl.keyFile(), ssl.keyPassword());
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            keyStore.load(null, null);
            keyStore.setKeyEntry("client", key, password, chain);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, password);
            return kmf.getKeyManagers();
        } catch (GeneralSecurityException | IOException e) {
            throw new PgTlsException("failed to load the client certificate/key for mutual TLS", e);
        }
    }

    /**
     * The TLS protocol list to enforce a min/max bound, intersected with the context's supported
     * protocols. With no bounds configured this is everything from {@link #DEFAULT_MIN_VERSION} up,
     * so the enabled set is the driver's decision rather than the JVM's current default.
     */
    static String[] protocols(SSLContext context, @Nullable String minVersion, @Nullable String maxVersion) {
        int lo = versionIndex(minVersion != null ? minVersion : DEFAULT_MIN_VERSION);
        int hi = maxVersion != null ? versionIndex(maxVersion) : TLS_VERSIONS.size() - 1;
        if (lo > hi) {
            throw new PgConfigurationException(
                    "ssl min protocol " + minVersion + " is newer than max protocol " + maxVersion);
        }
        List<String> result = new ArrayList<>();
        for (String protocol : context.getSupportedSSLParameters().getProtocols()) {
            int idx = TLS_VERSIONS.indexOf(protocol);
            if (idx >= lo && idx <= hi) {
                result.add(protocol);
            }
        }
        if (result.isEmpty()) {
            throw new PgConfigurationException("no TLS protocol versions available in the requested range");
        }
        return result.toArray(new String[0]);
    }

    private static int versionIndex(String version) {
        int idx = TLS_VERSIONS.indexOf(version);
        if (idx < 0) {
            throw new PgConfigurationException("unknown TLS protocol version: " + version);
        }
        return idx;
    }

    private static KeyStore trustStoreFrom(Path rootCertFile) throws GeneralSecurityException, IOException {
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        int i = 0;
        try (InputStream in = new ByteArrayInputStream(LocalFiles.readRegularFile(rootCertFile))) {
            for (Certificate cert : factory.generateCertificates(in)) {
                trustStore.setCertificateEntry("ca-" + (i++), cert);
            }
        }
        return trustStore;
    }

    private static Certificate[] loadCertificateChain(Path certFile) throws GeneralSecurityException, IOException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        try (InputStream in = new ByteArrayInputStream(LocalFiles.readRegularFile(certFile))) {
            Collection<? extends Certificate> certs = factory.generateCertificates(in);
            return certs.toArray(new Certificate[0]);
        }
    }

    private static Collection<? extends CRL> loadCrls(Path crlFile) throws GeneralSecurityException, IOException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        try (InputStream in = new ByteArrayInputStream(LocalFiles.readRegularFile(crlFile))) {
            return factory.generateCRLs(in);
        }
    }

    private static PrivateKey loadPrivateKey(Path keyFile, @Nullable Secret password)
            throws GeneralSecurityException, IOException {
        byte[] raw = LocalFiles.readRegularFile(keyFile);
        String text = new String(raw, StandardCharsets.US_ASCII);
        byte[] der;
        boolean encrypted;
        if (text.contains("-----BEGIN")) {
            if (text.contains("RSA PRIVATE KEY") || text.contains("EC PRIVATE KEY")) {
                throw new PgConfigurationException(
                        "PKCS#1 private keys are not supported; convert " + keyFile + " to PKCS#8");
            }
            // Match the marker line, not the whole file: leading commentary must not misdetect.
            encrypted = text.contains("-----BEGIN ENCRYPTED PRIVATE KEY-----");
            der = decodePem(text);
        } else {
            encrypted = false;
            der = raw;
        }
        PKCS8EncodedKeySpec spec = encrypted ? decryptPkcs8(der, password) : new PKCS8EncodedKeySpec(der);
        return generatePrivateKey(spec);
    }

    private static PKCS8EncodedKeySpec decryptPkcs8(byte[] der, @Nullable Secret password)
            throws GeneralSecurityException, IOException {
        char[] pw = password != null ? password.chars() : new char[0]; // caller-owned alias; do NOT zero
        EncryptedPrivateKeyInfo info = new EncryptedPrivateKeyInfo(der);
        SecretKeyFactory skf = SecretKeyFactory.getInstance(info.getAlgName());
        PBEKeySpec keySpec = new PBEKeySpec(pw);
        SecretKey secret;
        try {
            secret = skf.generateSecret(keySpec);
        } finally {
            keySpec.clearPassword(); // zero the PBEKeySpec's own copy of the passphrase (ADR-0010)
        }
        Cipher cipher = Cipher.getInstance(info.getAlgName());
        cipher.init(Cipher.DECRYPT_MODE, secret, info.getAlgParameters());
        return info.getKeySpec(cipher);
    }

    private static PrivateKey generatePrivateKey(PKCS8EncodedKeySpec spec) {
        for (String algorithm : List.of("RSA", "EC", "DSA", "EdDSA")) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec);
            } catch (GeneralSecurityException ignored) {
                // try the next key algorithm
            }
        }
        throw new PgTlsException("unsupported client private key algorithm (expected RSA, EC, DSA, or EdDSA)");
    }

    /**
     * Decodes the base64 body between the first PEM BEGIN/END markers, ignoring any text outside
     * the envelope: openssl-style "Bag Attributes" and {@code #} comments commonly precede the
     * block, and libpq's key loading tolerates them (N1.18 residual).
     */
    private static byte[] decodePem(String text) {
        StringBuilder base64 = new StringBuilder();
        boolean inEnvelope = false;
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("-----BEGIN")) {
                inEnvelope = true;
                continue;
            }
            if (trimmed.startsWith("-----END")) {
                break;
            }
            if (inEnvelope && !trimmed.isEmpty()) {
                base64.append(trimmed);
            }
        }
        return Base64.getDecoder().decode(base64.toString());
    }
}
