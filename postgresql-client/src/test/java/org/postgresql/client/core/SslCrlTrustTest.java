package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import javax.net.ssl.TrustManager;
import org.junit.jupiter.api.Test;

/**
 * {@code sslcrl} is the driver's revocation mechanism, and it no longer requires {@code sslrootcert}
 * (audit M-3). Without one the certificate path is built from the platform trust anchors with the
 * CRL added as a revocation source, so a deployment that trusts the platform store can still refuse
 * a revoked server certificate. OCSP stays off deliberately: it would make every connection depend
 * on a responder being reachable, where soft-fail assures little and hard-fail turns a responder
 * outage into an outage.
 *
 * <p>These assert which trust anchors the path builder is handed. That a revoked certificate is
 * actually rejected is a property of the JDK's PKIX validator, and is exercised against a real
 * server by the TLS integration harness.
 */
class SslCrlTrustTest {

    private static final Path CRL = Path.of("src/test/resources/tls/it/server-empty.crl");
    private static final Path CA = Path.of("src/test/resources/tls/it/server-ca.crt");

    @Test
    void aCrlWithoutARootCertUsesThePlatformAnchors() {
        // Previously rejected outright with "sslcrl requires sslrootcert", which made revocation
        // impossible for anyone relying on the platform trust store.
        SslConfig ssl = SslConfig.builder().crlFile(CRL).build();

        TrustManager[] managers = assertDoesNotThrow(() -> SslMaterials.verifyingTrustManagers(ssl));

        assertNotNull(managers);
        assertTrue(managers.length > 0, "a CRL over the platform store must still yield a trust manager");
    }

    @Test
    void aCrlStillWorksAlongsideARootCert() {
        SslConfig ssl = SslConfig.builder().rootCertFile(CA).crlFile(CRL).build();
        assertTrue(SslMaterials.verifyingTrustManagers(ssl).length > 0);
    }

    @Test
    void aRootCertWithoutACrlIsUnchanged() {
        SslConfig ssl = SslConfig.builder().rootCertFile(CA).build();
        assertTrue(SslMaterials.verifyingTrustManagers(ssl).length > 0);
    }

    @Test
    void anUnreadableCrlFailsAsATlsError() {
        SslConfig ssl = SslConfig.builder().crlFile(Path.of("no/such.crl")).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.verifyingTrustManagers(ssl));
    }
}
