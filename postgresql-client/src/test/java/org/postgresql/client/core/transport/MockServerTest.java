package org.postgresql.client.core.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.ProtocolDecoder;
import org.postgresql.client.protocol.ProtocolEncoder;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.postgresql.client.protocol.message.PasswordMessage;
import org.postgresql.client.protocol.message.Query;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.RowDescription;
import org.postgresql.client.protocol.message.SSLRequest;
import org.postgresql.client.protocol.message.StartupMessage;

class MockServerTest {

    private static final StartupMessage STARTUP =
            new StartupMessage(ProtocolConstants.PROTOCOL_3_0, List.of(new StartupMessage.Parameter("user", "app")));

    private static void write(MockServer server, Object message) {
        ProtocolEncoder encoder = new ProtocolEncoder();
        if (message instanceof StartupMessage m) {
            encoder.write(m);
        } else if (message instanceof SSLRequest m) {
            encoder.write(m);
        } else if (message instanceof Query m) {
            encoder.write(m);
        } else if (message instanceof PasswordMessage m) {
            encoder.write(m);
        }
        server.write(encoder.toByteArray());
    }

    private static List<BackendMessage> drain(MockServer server, ProtocolDecoder decoder) {
        List<BackendMessage> messages = new ArrayList<>();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = server.read(buffer, 0, buffer.length)) > 0) {
            decoder.feed(buffer, 0, n);
            BackendMessage message;
            while ((message = decoder.next()) != null) {
                // decoder.next() reuses one DataRow instance per row (task 3), so snapshot each into an
                // independent copy before collecting -- this test keeps rows in a list and reads them later.
                messages.add(message instanceof DataRow row ? snapshot(row) : message);
            }
        }
        return messages;
    }

    /** An independent copy of a transient DataRow (its own payload), safe to retain past the next read. */
    private static DataRow snapshot(DataRow row) {
        int columns = row.columnCount();
        int[] offsets = new int[columns];
        int[] lengths = new int[columns];
        for (int i = 0; i < columns; i++) {
            offsets[i] = row.columnOffset(i);
            lengths[i] = row.columnLength(i);
        }
        return new DataRow(row.payload().clone(), offsets, lengths);
    }

    @Test
    void trustStartupFlow() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(
                        BackendWire.authenticationOk(),
                        BackendWire.parameterStatus("server_version", "18.0"),
                        BackendWire.backendKeyData(42, 99),
                        BackendWire.readyForQuery('I')));

        write(server, STARTUP);
        List<BackendMessage> messages = drain(server, new ProtocolDecoder());

        assertEquals(4, messages.size());
        assertInstanceOf(AuthenticationRequest.Ok.class, messages.get(0));
        assertEquals("18.0", ((ParameterStatus) messages.get(1)).value());
        assertEquals(42, ((BackendKeyData) messages.get(2)).processId());
        assertInstanceOf(ReadyForQuery.class, messages.get(3));
    }

    @Test
    void cleartextAuthRoundTrip() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(BackendWire.authenticationCleartextPassword()))
                .onMessage((s, frame) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));

        ProtocolDecoder decoder = new ProtocolDecoder();
        write(server, STARTUP);
        List<BackendMessage> first = drain(server, decoder);
        assertEquals(1, first.size());
        assertInstanceOf(AuthenticationRequest.CleartextPassword.class, first.get(0));

        write(server, new PasswordMessage("hunter2".getBytes(StandardCharsets.UTF_8)));
        List<BackendMessage> second = drain(server, decoder);
        assertInstanceOf(AuthenticationRequest.Ok.class, second.get(0));
        assertInstanceOf(ReadyForQuery.class, second.get(1));
    }

    @Test
    void sslRequestRefusedThenStartup() {
        MockServer server = new MockServer().onStartup((s, frame) -> {
            if (MockServer.isEncryptionRequest(frame)) {
                s.send(new byte[] {'N'}); // refuse TLS
            } else {
                s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I'));
            }
        });

        write(server, SSLRequest.instance());
        byte[] sslReply = new byte[1];
        assertEquals(1, server.read(sslReply, 0, 1));
        assertEquals('N', sslReply[0]);

        write(server, STARTUP);
        List<BackendMessage> messages = drain(server, new ProtocolDecoder());
        assertInstanceOf(AuthenticationRequest.Ok.class, messages.get(0));
        assertInstanceOf(ReadyForQuery.class, messages.get(1));
    }

    @Test
    void simpleQueryFlow() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')))
                .onMessage((s, frame) -> s.send(
                        BackendWire.rowDescription("id", "name"),
                        BackendWire.dataRow("1", "alice"),
                        BackendWire.dataRow("2", null),
                        BackendWire.commandComplete("SELECT 2"),
                        BackendWire.readyForQuery('I')));

        ProtocolDecoder decoder = new ProtocolDecoder();
        write(server, STARTUP);
        drain(server, decoder);

        write(server, new Query("SELECT id, name FROM users"));
        List<BackendMessage> messages = drain(server, decoder);

        assertEquals(2, ((RowDescription) messages.get(0)).fieldCount());
        assertEquals("alice", new String(((DataRow) messages.get(1)).column(1).toByteArray()));
        assertEquals(null, ((DataRow) messages.get(2)).column(1));
        assertEquals(2, ((CommandComplete) messages.get(3)).affectedRows());
        assertInstanceOf(ReadyForQuery.class, messages.get(4));
    }
}
