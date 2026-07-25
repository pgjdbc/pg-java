package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.ChannelBindingMode;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.SslConfig;
import org.postgresql.client.core.SslMode;

/**
 * The channel-binding policy spectrum against a real, TLS-enabled PostgreSQL (ADR-0009,
 * ADR-0003). {@link TlsIT} already pins the two boundary cases (channelBinding=require over
 * TLS succeeds, and channelBinding=require without TLS fails closed); this class fills in the
 * rest of the matrix, crossing each {@link ChannelBindingMode} with both encrypted and
 * plaintext transports and across the verify-ca / verify-full certificate modes.
 *
 * <p>Every positive case confirms the negotiated transport from the server's own view via
 * {@code pg_stat_ssl}, so a passing test means the backend genuinely agreed (or declined) to
 * encrypt, not merely that the client believed it did. The intent is to show that DISABLE and
 * PREFER never fail closed on the channel-binding axis: DISABLE always uses plain SCRAM, while
 * PREFER opportunistically negotiates SCRAM PLUS over TLS yet falls back gracefully to plain
 * SCRAM when there is no encrypted channel to bind to.
 */
@Timeout(120)
class ChannelBindingModesIT extends AbstractTlsPostgresIT {

    /**
     * Channel binding rides on SCRAM, which shipped in PG 10 (and pg_stat_ssl, which every
     * positive case consults, in 9.5), so the whole class skips on older servers.
     */
    @BeforeAll
    static void requireScram() {
        assumeServerAtLeast("SCRAM authentication", 10);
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
    void channelBindingDisableOverTlsConnects() {
        // DISABLE forces plain SCRAM even though TLS is present; the session is still encrypted.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .channelBinding(ChannelBindingMode.DISABLE)
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "channelBinding=disable over TLS must still yield an encrypted session");
        }
    }

    @Test
    void channelBindingPreferOverTlsConnects() {
        // PREFER negotiates SCRAM PLUS when TLS is available, which it is here.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .channelBinding(ChannelBindingMode.PREFER)
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "channelBinding=prefer over TLS must complete SCRAM PLUS on an encrypted session");
        }
    }

    @Test
    void channelBindingPreferWithoutTlsConnects() {
        // PREFER must fall back gracefully to plain SCRAM when there is no channel to bind to.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.DISABLE)
                .channelBinding(ChannelBindingMode.PREFER)
                .build())) {
            assertTrue(connection.isOpen(), "channelBinding=prefer without TLS must still connect");
            assertFalse(
                    sessionIsEncrypted(connection),
                    "channelBinding=prefer without TLS must leave the session plaintext");
        }
    }

    @Test
    void channelBindingDisableWithoutTlsConnects() {
        // DISABLE plus no TLS is the plain-SCRAM-over-plaintext baseline.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.DISABLE)
                .channelBinding(ChannelBindingMode.DISABLE)
                .build())) {
            assertTrue(connection.isOpen(), "channelBinding=disable without TLS must connect");
            assertFalse(
                    sessionIsEncrypted(connection),
                    "channelBinding=disable without TLS must leave the session plaintext");
        }
    }

    @Test
    void channelBindingRequireOverVerifyFull() {
        assumeServerAtLeast("SCRAM channel binding (SCRAM-SHA-256-PLUS)", 11);
        // Channel binding must work on a fully certificate- and hostname-verified connection.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .channelBinding(ChannelBindingMode.REQUIRE)
                .sslConfig(trustingCa())
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection), "channelBinding=require over verify-full must complete SCRAM PLUS");
        }
    }

    @Test
    void channelBindingRequireOverVerifyCa() {
        assumeServerAtLeast("SCRAM channel binding (SCRAM-SHA-256-PLUS)", 11);
        // Channel binding must work on a certificate-verified (but not hostname-verified) connection.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .channelBinding(ChannelBindingMode.REQUIRE)
                .sslConfig(trustingCa())
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection), "channelBinding=require over verify-ca must complete SCRAM PLUS");
        }
    }
}
