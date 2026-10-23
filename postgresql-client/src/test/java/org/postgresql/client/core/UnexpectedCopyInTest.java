package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.MessageType;

/**
 * A COPY FROM STDIN later in a multi-statement string leaves the server waiting for data. The drain
 * has to answer it with CopyFail rather than read on: the next message would never come.
 */
@Timeout(30)
class UnexpectedCopyInTest {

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
    void trailingCopyInIsRefusedWithCopyFail() {
        List<Character> received = new ArrayList<>();
        MockServer server = new MockServer().onMessage((s, f) -> {
            received.add((char) f.type());
            if (f.type() == MessageType.Frontend.QUERY && received.size() == 1) {
                s.send(
                        BackendWire.rowDescription("?column?"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.copyInResponse(1));
            } else if (f.type() == MessageType.Frontend.COPY_FAIL) {
                s.send(
                        BackendWire.errorResponse("ERROR", "57014", "COPY from stdin failed"),
                        BackendWire.readyForQuery('I'));
            } else {
                s.send(
                        BackendWire.rowDescription("?column?"),
                        BackendWire.dataRow("2"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
        CoreConnection connection = connect(server);

        PgException e = assertThrows(PgException.class, () -> {
            try (PgResultStream rs = connection.execute("SELECT 1; COPY t FROM STDIN")) {
                assertTrue(rs.next());
                assertFalse(rs.next());
            }
        });
        assertTrue(e.getMessage().contains("COPY"), e.getMessage());
        assertEquals(List.of('Q', 'f'), received);
        assertFalse(connection.isBroken());
        try (PgResultStream rs = connection.execute("SELECT 2")) {
            assertTrue(rs.next(), "the connection is usable again");
        }
    }
}
