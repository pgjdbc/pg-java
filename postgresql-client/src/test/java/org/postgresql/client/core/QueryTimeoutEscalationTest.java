package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * The query-timeout second stage (N1.21): when the out-of-band cancel does not end the query
 * within the grace period, the escalation closes the transport and marks the connection broken
 * so a blocked read fails instead of waiting forever; a disarmed escalation must no-op.
 */
class QueryTimeoutEscalationTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
    }

    private static CoreConnection connect(MockServer server) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config(), HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config(), startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void escalationClosesTheTransportAndMarksBroken() {
        MockServer server = new MockServer();
        CoreConnection connection = connect(server);
        AtomicBoolean inFlight = new AtomicBoolean(true);

        connection.queryTimeouts.escalateStuckCancel(inFlight);

        assertFalse(inFlight.get(), "the escalation consumes the in-flight flag");
        assertTrue(connection.isBroken(), "the connection must report broken after the socket close");
        assertFalse(server.isOpen(), "the transport must be closed so a blocked read fails");
    }

    @Test
    void escalationIsSingleShot() {
        MockServer server = new MockServer();
        CoreConnection connection = connect(server);
        AtomicBoolean inFlight = new AtomicBoolean(true);

        connection.queryTimeouts.escalateStuckCancel(inFlight);
        // A second firing (or a race with the disarm) finds the flag cleared and no-ops.
        connection.queryTimeouts.escalateStuckCancel(inFlight);

        assertTrue(connection.isBroken());
    }

    @Test
    void escalationNoOpsWhenTheQueryAlreadyCompleted() {
        MockServer server = new MockServer();
        CoreConnection connection = connect(server);
        // The disarm (stream complete/close) cleared the flag before the grace period expired.
        AtomicBoolean inFlight = new AtomicBoolean(false);

        connection.queryTimeouts.escalateStuckCancel(inFlight);

        assertFalse(connection.isBroken(), "a completed query must not have its connection killed");
        assertTrue(server.isOpen(), "the transport must stay open for the next query");
    }
}
