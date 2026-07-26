package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.framing.Frame;

/**
 * Task 1: a named prepared statement is described once at prepare time, so its execute sends only
 * Bind + Execute + Sync -- no portal Describe -- and the server returns no RowDescription. The stream
 * is seeded with the statement's execute-time metadata, adjusted to the Bind's result formats, so a
 * binary-preferring column still decodes as binary without a RowDescription to announce it.
 */
class PreparedExecuteSkipsDescribeTest {

    /** Records every frontend frame type, and answers prepare/execute like a real server would. */
    private static final class Script implements MockServer.Reaction {
        final List<Character> frontendTypes = new ArrayList<>();
        private boolean sawParse;
        private boolean sawBind;

        @Override
        public void react(MockServer server, Frame frame) {
            char type = (char) frame.type();
            frontendTypes.add(type);
            switch (type) {
                case 'P' -> sawParse = true;
                case 'B' -> sawBind = true;
                case 'S' -> {
                    if (sawParse && !sawBind) {
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.parameterDescription(),
                                BackendWire.rowDescription1("n", Oids.INT4, ProtocolConstants.FORMAT_TEXT),
                                BackendWire.readyForQuery('I'));
                    } else if (sawBind) {
                        // Named execute: no portal Describe was sent, so no RowDescription is returned.
                        server.send(
                                BackendWire.bindComplete(),
                                BackendWire.dataRowBinary(new byte[] {0, 0, 0, 7}),
                                BackendWire.commandComplete("SELECT 1"),
                                BackendWire.readyForQuery('I'));
                    }
                    sawParse = false;
                    sawBind = false;
                }
                default -> {
                    /* Describe/Execute answered on Sync */
                }
            }
        }
    }

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void namedExecuteSendsBindExecuteSyncWithoutDescribe() {
        Script script = new Script();
        try (CoreConnection conn = connect(new MockServer().onMessage(script))) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                // The Bind requested binary for the int4 column, and the seeded metadata reflects it,
                // so the value decodes as binary even though no RowDescription announced the format.
                assertEquals(
                        ProtocolConstants.FORMAT_BINARY, rs.metadata().column(1).format());
                assertEquals(7, rs.currentRow().getInt(1));
            }

            // Assert before the connection closes (which would append a trailing Terminate frame).
            // Prepare frames then execute frames: Parse, Describe, Sync | Bind, Execute, Sync.
            assertEquals(List.of('P', 'D', 'S', 'B', 'E', 'S'), script.frontendTypes);
            // Exactly one Describe overall: the statement Describe at prepare; the execute sends none.
            assertEquals(1, script.frontendTypes.stream().filter(t -> t == 'D').count());
        }
    }
}
