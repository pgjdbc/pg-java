package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.AuthExchange;
import org.postgresql.client.core.auth.Authenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.message.AuthenticationRequest;

/**
 * The orchestration must zero any driver-owned auth secret by calling {@link Authenticator#cleanup}
 * on every handshake exit -- crucially on a failed login, not only on success. Regression coverage
 * for N2.8 (analysis-003 S1).
 */
class StartupOrchestratorCleanupTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
    }

    /** Counts cleanup() calls; handle() is a no-op (unreached for a trust or immediate-error startup). */
    private static final class CleanupSpy implements Authenticator {
        int cleanups = 0;

        @Override
        public void handle(AuthenticationRequest request, AuthExchange exchange) {}

        @Override
        public void cleanup() {
            cleanups++;
        }
    }

    private static void run(MockServer server, Authenticator authenticator) {
        WireChannel channel = new WireChannel(server, config().sizeLimits());
        new StartupOrchestrator(channel, config(), HostAndPort.of("h"), authenticator, PgConnectionListener.NO_OP)
                .run();
    }

    @Test
    void cleanupRunsOnSuccessfulStartup() {
        CleanupSpy auth = new CleanupSpy();
        MockServer server = new MockServer()
                .onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        run(server, auth);
        assertEquals(1, auth.cleanups);
    }

    @Test
    void cleanupRunsWhenStartupFails() {
        // The regression case: a FATAL ErrorResponse (failed login) must still zero the auth secret.
        CleanupSpy auth = new CleanupSpy();
        MockServer server = new MockServer()
                .onStartup((s, f) ->
                        s.send(BackendWire.errorResponse("FATAL", "28P01", "password authentication failed")));
        assertThrows(PgAuthenticationException.class, () -> run(server, auth));
        assertEquals(1, auth.cleanups);
    }
}
