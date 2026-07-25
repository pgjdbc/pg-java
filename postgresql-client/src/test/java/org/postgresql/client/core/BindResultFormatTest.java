package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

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
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;

/**
 * Pins the wire-level result-format behaviour behind misc-improvements #8 (reaching binary result
 * formats): the named/prepared path requests per-column BINARY for a binary-preferring column
 * (int4), while the unnamed fast path stays all-text because the columns are unknown at Bind time.
 * The assertion reads the result-format array straight out of the outbound Bind payload, so a
 * regression that dropped binary from the wire would be caught here.
 */
class BindResultFormatTest {

    private static final String SELECT = "SELECT id FROM t";

    /** Scripts the extended-protocol exchanges and captures the first outbound Bind's formats. */
    private static final class Script implements MockServer.Reaction {
        int[] bindResultFormatCodes;
        private boolean sawParse;
        private boolean sawBind;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> sawParse = true;
                case 'B' -> {
                    sawBind = true;
                    if (bindResultFormatCodes == null) {
                        bindResultFormatCodes = readBindResultFormats(frame.payloadReader());
                    }
                }
                case 'S' -> {
                    if (sawParse && !sawBind) {
                        // prepare(): Parse + Describe.statement + Sync -> describe the int4 column
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.parameterDescription(),
                                BackendWire.rowDescription1("id", Oids.INT4, ProtocolConstants.FORMAT_TEXT),
                                BackendWire.readyForQuery('I'));
                    } else if (sawBind) {
                        // bind/execute. The unnamed path parses and describes the portal in the same
                        // batch, so a RowDescription (with the Bind's actual formats) arrives; the named
                        // prepared path skips the portal Describe (task 1), so none does.
                        if (sawParse) {
                            server.send(
                                    BackendWire.parseComplete(),
                                    BackendWire.bindComplete(),
                                    BackendWire.rowDescription1("id", Oids.INT4, ProtocolConstants.FORMAT_BINARY));
                        } else {
                            server.send(BackendWire.bindComplete());
                        }
                        server.send(
                                BackendWire.dataRowBinary(new byte[] {0, 0, 0, 1}),
                                BackendWire.commandComplete("SELECT 1"),
                                BackendWire.readyForQuery('I'));
                    } else {
                        server.send(BackendWire.readyForQuery('I'));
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

    /** Reads the result-format code array out of a Bind payload (mirrors {@code Bind.encode}). */
    private static int[] readBindResultFormats(PgReadBuffer buf) {
        buf.readCString(); // portal name
        buf.readCString(); // statement name
        int paramFormatCount = buf.readUnsignedShort();
        for (int i = 0; i < paramFormatCount; i++) {
            buf.readShort();
        }
        int paramValueCount = buf.readUnsignedShort();
        for (int i = 0; i < paramValueCount; i++) {
            int len = buf.readInt();
            if (len >= 0) {
                buf.skip(len);
            }
        }
        int resultFormatCount = buf.readUnsignedShort();
        int[] codes = new int[resultFormatCount];
        for (int i = 0; i < resultFormatCount; i++) {
            codes[i] = buf.readShort();
        }
        return codes;
    }

    private static CoreConnection connect(MockServer server, PgConnectionConfig config) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static void runSelect(CoreConnection connection) {
        try (PgResultStream rs = connection.execute(SELECT, List.of())) {
            rs.next();
        }
    }

    @Test
    void namedStatementBindRequestsBinaryForBinaryPreferringColumn() {
        Script script = new Script();
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .prepareThreshold(1) // promote to a named statement on the first execute
                .build();
        CoreConnection connection = connect(new MockServer().onMessage(script), config);

        runSelect(connection);

        assertNotNull(script.bindResultFormatCodes, "a Bind must have been sent");
        assertArrayEquals(
                new int[] {ProtocolConstants.FORMAT_BINARY},
                script.bindResultFormatCodes,
                "named-statement Bind must request per-column binary for an int4 column");
    }

    @Test
    void unnamedStatementBindStaysAllText() {
        Script script = new Script();
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .preparedStatementCacheQueries(0) // no cache -> always the unnamed fast path
                .build();
        CoreConnection connection = connect(new MockServer().onMessage(script), config);

        runSelect(connection);

        assertNotNull(script.bindResultFormatCodes, "a Bind must have been sent");
        assertArrayEquals(
                new int[0],
                script.bindResultFormatCodes,
                "unnamed Bind must stay all-text (columns unknown at Bind time)");
    }
}
