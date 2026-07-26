package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.ProtocolVersionPolicy;
import org.postgresql.client.protocol.ProtocolConstants;

/**
 * Protocol-version negotiation against a real server (ADR-0004). Until this landed the 3.2 path had
 * only ever run against {@code MockServer}: ADR-0004 claimed "CI exercises both the 3.0-default and
 * the 3.2-latest paths", but no integration test set {@code protocolVersion} at all, so the
 * {@code NegotiateProtocolVersion} downgrade had never been answered by an actual PostgreSQL.
 *
 * <p>Both directions matter and both are covered here, on whatever server the matrix leg supplies:
 *
 * <ul>
 *   <li>PG18+ accepts 3.2, so {@code latest} must negotiate up and the session must work.
 *   <li>Every older server answers {@code NegotiateProtocolVersion}, so {@code latest} must fall
 *       back to 3.0 and the session must still work -- the case a mock cannot really vouch for,
 *       since the mock's reply is written by the same person as the expectation.
 * </ul>
 *
 * <p>A query runs after negotiation in both cases. The version number alone proves nothing useful:
 * the point is that whatever we negotiated leaves a usable session behind, cancellation key
 * included (3.2 made the secret variable-length, 4..256 bytes, where 3.0 always sent 4).
 */
class ProtocolVersionNegotiationIT extends AbstractPostgresIT {

    /** The version the server under test should settle on when the client requests {@code latest}. */
    private static int expectedNegotiatedVersion() {
        return serverMajorVersion() >= 18 ? ProtocolConstants.PROTOCOL_3_2 : ProtocolConstants.PROTOCOL_3_0;
    }

    @Test
    void latestNegotiatesUpOnPg18AndFallsBackOnOlderServers() {
        try (PgConnection connection = PgConnections.connect(connectionConfig()
                .protocolVersionPolicy(ProtocolVersionPolicy.LATEST)
                .build())) {
            assertEquals(
                    expectedNegotiatedVersion(),
                    connection.negotiatedProtocolVersion(),
                    () -> "server major " + serverMajorVersion() + " should negotiate "
                            + describe(expectedNegotiatedVersion()));
            assertUsableSession(connection);
        }
    }

    @Test
    void explicitThreeZeroAlwaysConnects() {
        try (PgConnection connection = PgConnections.connect(connectionConfig()
                .protocolVersionPolicy(ProtocolVersionPolicy.V3_0)
                .build())) {
            assertEquals(ProtocolConstants.PROTOCOL_3_0, connection.negotiatedProtocolVersion());
            assertUsableSession(connection);
        }
    }

    /**
     * The negotiated session actually works: a round trip returns the right value, and the server
     * sent a cancellation key we can carry (its width is protocol-dependent, so a 3.2 session that
     * mis-decoded the variable-length secret would show up here rather than at cancel time).
     */
    private static void assertUsableSession(PgConnection connection) {
        try (PgResultStream rows = connection.execute("SELECT 42")) {
            assertTrue(rows.next(), "expected one row");
            assertEquals(42, rows.currentRow().getInt(1));
        }
        // A positive PID proves the BackendKeyData decoded. Its secret width is validated where it
        // is parsed (BackendKeyData.decode rejects anything under 4 bytes), so a 3.2 session that
        // mis-read the variable-length secret fails at the protocol layer, not here.
        assertTrue(connection.backendProcessId() > 0, "expected a decoded cancellation key");
    }

    private static String describe(int versionCode) {
        return ProtocolConstants.protocolMajor(versionCode) + "." + ProtocolConstants.protocolMinor(versionCode);
    }
}
