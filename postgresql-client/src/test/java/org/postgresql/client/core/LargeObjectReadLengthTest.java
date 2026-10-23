package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.MessageType;

/** An {@code lo_read} reply longer than requested would overrun a caller's buffer sized by the request. */
class LargeObjectReadLengthTest {

    private static byte[] functionCallResponse(byte[] result) {
        return ByteBuffer.allocate(1 + 4 + 4 + result.length)
                .put((byte) 'V')
                .putInt(4 + 4 + result.length)
                .putInt(result.length)
                .put(result)
                .array();
    }

    /** Opens fd 7, then answers every lo_read with {@code readReply}. */
    private static PgLargeObject open(byte[] readReply) {
        int[] calls = {0};
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (f.type() == MessageType.Frontend.FUNCTION_CALL) {
                byte[] result = calls[0]++ == 0 ? new byte[] {0, 0, 0, 7} : readReply;
                s.send(functionCallResponse(result), BackendWire.readyForQuery('T'));
            }
        });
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
        CoreConnection connection =
                new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
        return connection.openLargeObject(1234, LargeObjects.INV_READ);
    }

    @Test
    void longerReplyThanRequestedIsRefused() {
        PgLargeObject lo = open(new byte[1000]);
        assertThrows(PgException.class, () -> lo.read(4));
    }

    @Test
    void shortOrExactRepliesAreReturned() {
        assertArrayEquals(new byte[] {1, 2}, open(new byte[] {1, 2}).read(4));
        assertArrayEquals(new byte[] {1, 2, 3, 4}, open(new byte[] {1, 2, 3, 4}).read(4));
    }
}
