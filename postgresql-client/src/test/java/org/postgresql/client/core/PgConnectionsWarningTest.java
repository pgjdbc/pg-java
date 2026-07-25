package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.HostAndPort;

/** The connect-time warning classifies unauthenticated transports and steers to verify-full (N2.3). */
class PgConnectionsWarningTest {

    private static final HostAndPort HOST = new HostAndPort("db.example.com", 5432);

    @Test
    void noWarningForExplicitOrValidatedChoices() {
        assertNull(PgConnections.unauthenticatedTransportWarning(HOST, SslMode.DISABLE, false, false));
        assertNull(PgConnections.unauthenticatedTransportWarning(HOST, SslMode.VERIFY_CA, true, false));
        assertNull(PgConnections.unauthenticatedTransportWarning(HOST, SslMode.VERIFY_FULL, true, false));
        // A Unix socket is local; no transport encryption is expected.
        assertNull(PgConnections.unauthenticatedTransportWarning(HOST, SslMode.PREFER, false, true));
    }

    @Test
    void warnsOnEncryptedButUnvalidatedTls() {
        String warning = PgConnections.unauthenticatedTransportWarning(HOST, SslMode.REQUIRE, true, false);
        assertTrue(
                warning != null
                        && warning.contains("NOT validated")
                        && warning.contains("verify-full")
                        && warning.contains("channel_binding=require"),
                warning);
    }

    @Test
    void warnsOnPlaintextFallback() {
        String warning = PgConnections.unauthenticatedTransportWarning(HOST, SslMode.PREFER, false, false);
        assertTrue(warning != null && warning.contains("NOT encrypted") && warning.contains("verify-full"), warning);
    }
}
