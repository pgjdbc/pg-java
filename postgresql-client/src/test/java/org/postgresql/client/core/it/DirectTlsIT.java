package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConfigurationException;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.SslConfig;
import org.postgresql.client.core.SslMode;
import org.postgresql.client.core.SslNegotiation;

/**
 * Direct TLS negotiation against a real, TLS-enabled PostgreSQL 17 server (ADR-0009, ADR-0003).
 * With {@code sslnegotiation=direct} the client starts the TLS handshake immediately, skipping
 * the historical {@code SSLRequest} round trip, which PG17+ servers support.
 *
 * <p>The positive path proves direct TLS yields a genuinely encrypted session across the
 * require/verify-ca/verify-full spectrum, confirmed from the server's own {@code pg_stat_ssl}
 * view; those tests skip (JUnit assumption) on pre-17 servers in the CI version matrix, where
 * the feature does not exist. The negative path proves direct TLS fails closed under modes that
 * permit plaintext: it requires {@code sslmode=require} or stronger because there is no
 * plaintext fallback, so pairing it with {@code prefer} or {@code disable} is a configuration
 * error -- those checks are client-side and run against every server version.
 */
@Timeout(120)
class DirectTlsIT extends AbstractTlsPostgresIT {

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

    /** Skips a positive-path test when the server predates direct TLS ({@code sslnegotiation}, PG17+). */
    private static void assumeDirectTlsServer() {
        assumeTrue(
                serverMajorVersion() >= 17,
                "direct TLS (sslnegotiation=direct) needs PostgreSQL 17+; server is " + serverMajorVersion());
    }

    @Test
    void directTlsWithRequireConnects() {
        assumeDirectTlsServer();
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslNegotiation(SslNegotiation.DIRECT)
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection), "direct TLS with sslmode=require must yield an encrypted session");
        }
    }

    @Test
    void directTlsWithVerifyFullConnects() {
        assumeDirectTlsServer();
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(trustingCa())
                .sslNegotiation(SslNegotiation.DIRECT)
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "direct TLS with verify-full and a matching SAN must connect and encrypt");
            // Sanity-check the encrypted session still round-trips a query.
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void directTlsWithVerifyCaConnects() {
        assumeDirectTlsServer();
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(trustingCa())
                .sslNegotiation(SslNegotiation.DIRECT)
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "direct TLS with verify-ca against the issuing CA must connect and encrypt");
        }
    }

    @Test
    void directTlsRejectedWithPreferMode() {
        // Direct TLS requires require-or-stronger; prefer permits a plaintext fallback that
        // direct cannot provide, so this is a configuration error (raised at connect time).
        assertThrows(
                PgConfigurationException.class,
                () -> PgConnections.connect(connectionConfig("localhost")
                        .sslMode(SslMode.PREFER)
                        .sslNegotiation(SslNegotiation.DIRECT)
                        .build()));
    }

    @Test
    void directTlsRejectedWithDisableMode() {
        // sslmode=disable cannot be combined with direct TLS: there is nothing to upgrade to.
        assertThrows(
                PgConfigurationException.class,
                () -> PgConnections.connect(connectionConfig("localhost")
                        .sslMode(SslMode.DISABLE)
                        .sslNegotiation(SslNegotiation.DIRECT)
                        .build()));
    }

    @Test
    void defaultNegotiationStillWorks() {
        // Contrast: the default POSTGRES negotiation (SSLRequest handshake) still encrypts,
        // confirming only the direct path carries the require-or-stronger restriction.
        try (CoreConnection connection = PgConnections.connect(
                connectionConfig("localhost").sslMode(SslMode.REQUIRE).build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "default (postgres) negotiation with sslmode=require must yield an encrypted session");
        }
    }
}
