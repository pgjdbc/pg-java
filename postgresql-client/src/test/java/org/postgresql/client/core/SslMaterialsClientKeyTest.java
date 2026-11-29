package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.net.ssl.KeyManager;
import javax.net.ssl.X509KeyManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Client-certificate key loading for mutual TLS (ADR-0009), without a server: the cheap
 * interim from the N2.5 follow-up, now part of the N1.18 negative-TLS matrix. Loads a client
 * certificate plus PKCS#8 private key through {@link SslMaterials#keyManagers}, proving the
 * plaintext path, the encrypted-PKCS#8 ({@code decryptPkcs8}) path with the right passphrase,
 * and that a wrong or missing passphrase and a legacy PKCS#1 key all fail closed.
 *
 * <p>The certificate and matching plaintext key are small throwaway self-signed test-only
 * materials checked in under {@code src/test/resources/tls/} (generated offline with openssl,
 * expiring far in the future); an X.509 certificate cannot be minted with public JDK APIs.
 * The encrypted variant ({@code test-client-enc.key}) is the same key encrypted by openssl with
 * PBES2, the format users actually have; its header holds the passphrase and command. The end-to-end
 * counterpart against a {@code clientcert}-enforcing server is {@code TlsNegativeMatrixIT}.
 */
class SslMaterialsClientKeyTest {

    private static final String PASSPHRASE = "correct-horse-battery";

    @TempDir
    static Path tempDir;

    private static Path certFile;
    private static Path keyFile;
    private static Path encryptedKeyFile;

    @BeforeAll
    static void materializeTestMaterials() throws Exception {
        certFile = copyResource("/tls/test-client.crt", "client.crt");
        keyFile = copyResource("/tls/test-client.key", "client.key");
        encryptedKeyFile = copyResource("/tls/test-client-enc.key", "client-enc.key");
    }

    /**
     * Copies a classpath PEM resource to a plain file, dropping the {@code #} comment header.
     * The driver tolerates the header ({@link #pemFilesWithLeadingCommentaryLoadDirectly}
     * proves it); the other tests use the stripped copy.
     */
    private static Path copyResource(String resource, String name) throws IOException {
        try (InputStream in = SslMaterialsClientKeyTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "missing test resource " + resource);
            StringBuilder out = new StringBuilder();
            for (String line : new String(in.readAllBytes(), StandardCharsets.US_ASCII).split("\\R")) {
                if (!line.startsWith("#")) {
                    out.append(line).append('\n');
                }
            }
            return Files.writeString(tempDir.resolve(name), out.toString(), StandardCharsets.US_ASCII);
        }
    }

    /** Copies a classpath PEM resource verbatim, explanatory comment header and all. */
    private static Path copyRawResource(String resource, String name) throws IOException {
        try (InputStream in = SslMaterialsClientKeyTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "missing test resource " + resource);
            return Files.write(tempDir.resolve(name), in.readAllBytes());
        }
    }

    /** Asserts the key managers actually expose the client key and its certificate chain. */
    private static void assertHoldsClientCredentials(KeyManager[] keyManagers) {
        assertNotNull(keyManagers, "key managers must be built when client cert material is configured");
        assertTrue(keyManagers.length > 0, "at least one key manager expected");
        assertTrue(keyManagers[0] instanceof X509KeyManager, "expected an X509KeyManager");
        X509KeyManager x509 = (X509KeyManager) keyManagers[0];
        assertNotNull(x509.getPrivateKey("client"), "the client private key must be loaded");
        assertEquals(1, x509.getCertificateChain("client").length, "the client certificate must be loaded");
    }

    @Test
    void plaintextPkcs8KeyLoads() {
        SslConfig ssl = SslConfig.builder().certFile(certFile).keyFile(keyFile).build();
        assertHoldsClientCredentials(SslMaterials.keyManagers(ssl));
    }

    @Test
    void pemFilesWithLeadingCommentaryLoadDirectly() throws IOException {
        // libpq tolerates text outside the PEM envelope ('#' comments, openssl Bag
        // Attributes); the checked-in resources keep their explanatory headers and must
        // load as-is, for the key (driver decodePem) and the cert (CertificateFactory) alike.
        Path rawCert = copyRawResource("/tls/test-client.crt", "raw.crt");
        Path rawKey = copyRawResource("/tls/test-client.key", "raw.key");
        SslConfig ssl = SslConfig.builder().certFile(rawCert).keyFile(rawKey).build();
        assertHoldsClientCredentials(SslMaterials.keyManagers(ssl));
    }

    @Test
    void commentMentioningEncryptedDoesNotMisdetectAPlaintextKey() throws IOException {
        // Encryption detection keys on the BEGIN marker line, not the word appearing anywhere.
        String commented = "# this comment mentions ENCRYPTED but the key below is not\n"
                + Files.readString(keyFile, StandardCharsets.US_ASCII);
        Path tricky = Files.writeString(tempDir.resolve("tricky.key"), commented, StandardCharsets.US_ASCII);
        SslConfig ssl = SslConfig.builder().certFile(certFile).keyFile(tricky).build();
        assertHoldsClientCredentials(SslMaterials.keyManagers(ssl));
    }

    @Test
    void encryptedPkcs8KeyLoadsWithRightPassphrase() {
        SslConfig ssl = SslConfig.builder()
                .certFile(certFile)
                .keyFile(encryptedKeyFile)
                .keyPassword(Secret.copyOf(PASSPHRASE))
                .build();
        assertHoldsClientCredentials(SslMaterials.keyManagers(ssl));
    }

    @Test
    void encryptedPkcs8KeyWithWrongPassphraseFailsClosed() {
        SslConfig ssl = SslConfig.builder()
                .certFile(certFile)
                .keyFile(encryptedKeyFile)
                .keyPassword(Secret.copyOf("not-the-passphrase"))
                .build();
        assertThrows(PgTlsException.class, () -> SslMaterials.keyManagers(ssl));
    }

    @Test
    void encryptedPkcs8KeyWithNoPassphraseFailsClosed() {
        SslConfig ssl =
                SslConfig.builder().certFile(certFile).keyFile(encryptedKeyFile).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.keyManagers(ssl));
    }

    @Test
    void legacyPkcs1KeyIsRejectedWithClearMessage() throws IOException {
        // The header alone identifies the unsupported format; the driver must say "PKCS#8"
        // before ever attempting to parse the payload.
        Path pkcs1 = Files.writeString(
                tempDir.resolve("client-pkcs1.key"),
                "-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----\n",
                StandardCharsets.US_ASCII);
        SslConfig ssl = SslConfig.builder().certFile(certFile).keyFile(pkcs1).build();
        PgConfigurationException error =
                assertThrows(PgConfigurationException.class, () -> SslMaterials.keyManagers(ssl));
        assertTrue(error.getMessage().contains("PKCS#8"), "should direct the user to PKCS#8: " + error.getMessage());
    }

    @Test
    void certWithoutKeyIsRejected() {
        SslConfig ssl = SslConfig.builder().certFile(certFile).build();
        assertThrows(PgConfigurationException.class, () -> SslMaterials.keyManagers(ssl));
    }

    @Test
    void keyWithoutCertIsRejected() {
        SslConfig ssl = SslConfig.builder().keyFile(keyFile).build();
        assertThrows(PgConfigurationException.class, () -> SslMaterials.keyManagers(ssl));
    }

    @Test
    void noClientMaterialYieldsNoKeyManagers() {
        assertNull(SslMaterials.keyManagers(SslConfig.defaults()), "no client cert configured means no key managers");
    }

    @Test
    void corruptKeyFileFailsClosed() throws IOException {
        Path garbage = Files.writeString(
                tempDir.resolve("garbage.key"),
                "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n",
                StandardCharsets.US_ASCII);
        SslConfig ssl = SslConfig.builder().certFile(certFile).keyFile(garbage).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.keyManagers(ssl));
    }

    @Test
    void missingKeyFileFailsClosed() {
        SslConfig ssl = SslConfig.builder()
                .certFile(certFile)
                .keyFile(tempDir.resolve("does-not-exist.key"))
                .build();
        assertThrows(PgTlsException.class, () -> SslMaterials.keyManagers(ssl));
    }
}
