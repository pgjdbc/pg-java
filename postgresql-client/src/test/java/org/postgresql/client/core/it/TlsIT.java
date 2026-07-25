package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.ChannelBindingMode;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.PgTlsException;
import org.postgresql.client.core.SslConfig;
import org.postgresql.client.core.SslMode;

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
    void cancelsOverTls() throws InterruptedException {
        try (CoreConnection connection = PgConnections.connect(
                connectionConfig("localhost").sslMode(SslMode.REQUIRE).build())) {
            assertTrue(sessionIsEncrypted(connection), "precondition: the connection under test must be TLS");
            // The out-of-band cancel side connection must itself negotiate TLS (A7-F5): on this
            // TLS-only path a plaintext cancel would never reach the backend and pg_sleep(30) would
            // run to completion instead of failing with 57014.
            Thread canceller = new Thread(
                    () -> {
                        try {
                            Thread.sleep(500);
                            connection.cancel();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } catch (RuntimeException ignored) {
                            // a cancel that races a completed query is harmless
                        }
                    },
                    "cancel-over-tls");
            canceller.start();
            PgException error = assertThrows(PgException.class, () -> {
                try (PgResultStream rs = connection.execute("SELECT pg_sleep(30)")) {
                    while (rs.next()) {
                        // drain; the cancel error is thrown while consuming
                    }
                }
            });
            canceller.join();
            assertEquals("57014", error.sqlState(), "a TLS cancel must reach the backend and cancel the query");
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
