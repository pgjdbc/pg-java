package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
import java.security.AlgorithmParameters;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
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
 * The encrypted-key variants are derived from the plaintext key at runtime with JDK crypto
 * (PBES2), so the passphrase paths need no extra checked-in secrets. The end-to-end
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
        encryptedKeyFile = writeEncryptedCopy(keyFile, PASSPHRASE, "client-enc.key");
    }

    /**
     * Copies a classpath PEM resource to a plain file, dropping the {@code #} comment header.
     * The driver tolerates the header ({@link #pemFilesWithLeadingCommentaryLoadDirectly}
     * proves it); the stripped copy keeps this class's own {@link #decodePem} helper simple.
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

    /**
     * Encrypts the plaintext PKCS#8 key under {@code passphrase} with PBES2
     * (PBKDF2-HmacSHA256 + AES-256-CBC, what modern openssl emits) using only public JDK
     * APIs, and writes it as a {@code BEGIN ENCRYPTED PRIVATE KEY} PEM file.
     */
    private static Path writeEncryptedCopy(Path plainKey, String passphrase, String name) throws Exception {
        byte[] plainDer = decodePem(Files.readString(plainKey, StandardCharsets.US_ASCII));
        String algorithm = "PBEWithHmacSHA256AndAES_256";
        SecretKey secret =
                SecretKeyFactory.getInstance(algorithm).generateSecret(new PBEKeySpec(passphrase.toCharArray()));
        Cipher cipher = Cipher.getInstance(algorithm);
        cipher.init(Cipher.ENCRYPT_MODE, secret);
        byte[] encrypted = cipher.doFinal(plainDer);
        // Re-house the cipher's parameters under the generic PBES2 name so the JDK can map
        // them to the PBES2 OID when encoding the EncryptedPrivateKeyInfo structure.
        AlgorithmParameters params = AlgorithmParameters.getInstance("PBES2");
        params.init(cipher.getParameters().getEncoded());
        byte[] der = new EncryptedPrivateKeyInfo(params, encrypted).getEncoded();
        StringBuilder pem = new StringBuilder("-----BEGIN ENCRYPTED PRIVATE KEY-----\n");
        pem.append(Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der));
        pem.append("\n-----END ENCRYPTED PRIVATE KEY-----\n");
        return Files.writeString(tempDir.resolve(name), pem.toString(), StandardCharsets.US_ASCII);
    }

    private static byte[] decodePem(String text) {
        StringBuilder base64 = new StringBuilder();
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("-----")) {
                base64.append(trimmed);
            }
        }
        return Base64.getDecoder().decode(base64.toString());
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

    @Test
    void jdkEncryptedVariantRoundTripsSanityCheck() throws Exception {
        // Guard for the helper itself: the runtime-encrypted PEM must decrypt back to the
        // exact plaintext PKCS#8 bytes with plain JDK crypto, independent of SslMaterials.
        byte[] plainDer = decodePem(Files.readString(keyFile, StandardCharsets.US_ASCII));
        byte[] encDer = decodePem(Files.readString(encryptedKeyFile, StandardCharsets.US_ASCII));
        EncryptedPrivateKeyInfo info = new EncryptedPrivateKeyInfo(encDer);
        SecretKey secret = SecretKeyFactory.getInstance(info.getAlgName())
                .generateSecret(new PBEKeySpec(PASSPHRASE.toCharArray()));
        Cipher cipher = Cipher.getInstance(info.getAlgName());
        cipher.init(Cipher.DECRYPT_MODE, secret, info.getAlgParameters());
        byte[] decrypted = info.getKeySpec(cipher).getEncoded();
        assertArrayEquals(plainDer, decrypted);
    }
}
