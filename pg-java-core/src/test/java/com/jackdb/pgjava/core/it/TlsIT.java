package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.ChannelBindingMode;
import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.PgTlsException;
import com.jackdb.pgjava.core.SslConfig;
import com.jackdb.pgjava.core.SslMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The TLS matrix against a real, TLS-enabled PostgreSQL (ADR-0009, ADR-0003). It proves both
 * the positive path (the spectrum from encrypt-only to full certificate and hostname
 * verification yields an encrypted session) and the security-critical negative path (an
 * untrusted CA, a hostname mismatch, and a channel-binding downgrade all fail closed).
 *
 * <p>Encryption is confirmed from the server's own view via {@code pg_stat_ssl}, so a passing
 * test means the backend genuinely negotiated TLS, not merely that the client believed it did.
 */
@Timeout(120)
class TlsIT extends AbstractTlsPostgresIT {

    /**
     * The suite verifies encryption from the server's own {@code pg_stat_ssl} view (9.5+);
     * on older servers the whole class skips rather than weakening the check.
     */
    @BeforeAll
    static void requirePgStatSsl() {
        assumeServerAtLeast("pg_stat_ssl", 9, 5);
    }

    /** Whether the server reports the current backend's connection as TLS-encrypted. */
    private static boolean sessionIsEncrypted(CoreConnection connection) {
        try (PgResultStream rs = connection.execute("SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()")) {
            assertTrue(rs.next(), "pg_stat_ssl should report a row for the current backend");
            return Boolean.TRUE.equals(rs.currentRow().getBoolean(1));
        }
    }

    private static SslConfig trustingCa() {
        return SslConfig.builder().rootCertFile(CA_CERT).build();
    }

    @Test
    void requireEncryptsTheSession() {
        try (CoreConnection connection = PgConnections.connect(
                connectionConfig("localhost").sslMode(SslMode.REQUIRE).build())) {
            assertTrue(sessionIsEncrypted(connection), "sslmode=require must yield an encrypted session");
        }
    }

    @Test
    void disableLeavesTheSessionPlaintext() {
        try (CoreConnection connection = PgConnections.connect(
                connectionConfig("localhost").sslMode(SslMode.DISABLE).build())) {
            assertFalse(sessionIsEncrypted(connection), "sslmode=disable must not encrypt the session");
        }
    }

    @Test
    void verifyCaWithTrustedRootConnects() {
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(trustingCa())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "verify-ca against the issuing CA must connect and encrypt");
        }
    }

    @Test
    void verifyFullWithMatchingHostnameConnects() {
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(trustingCa())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "verify-full with a matching SAN must connect and encrypt");
            // Sanity-check the encrypted session still round-trips a query.
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void verifyCaWithUntrustedRootFailsClosed() {
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(SslConfig.builder().rootCertFile(WRONG_CA_CERT).build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    @Test
    void verifyFullWithHostnameMismatchFailsClosed() {
        // The server cert's SAN lists DNS:localhost only, so connecting by IP must be rejected
        // by hostname verification even though the certificate itself chains to a trusted CA.
        PgConnectionConfig config = connectionConfig("127.0.0.1")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(trustingCa())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    @Test
    void channelBindingRequireSucceedsOverTls() {
        assumeServerAtLeast("SCRAM channel binding (SCRAM-SHA-256-PLUS)", 11);
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .channelBinding(ChannelBindingMode.REQUIRE)
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "channelBinding=require over TLS must complete SCRAM PLUS");
        }
    }

    @Test
    void channelBindingRequireWithoutTlsFailsClosed() {
        // Downgrade protection: require channel binding but offer no TLS to bind to.
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.DISABLE)
                .channelBinding(ChannelBindingMode.REQUIRE)
                .build();
        assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));
    }
}
