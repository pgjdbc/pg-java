package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * A runtime {@code ParameterStatus} the connection cannot live with throws out of the middle of a
 * response. The rest of that response is still on the wire, so the connection must be marked broken
 * rather than reused: on a pre-14 server, where the report precedes {@code CommandComplete}, the next
 * statement would otherwise read this one's tail and the one after it the next one's rows.
 */
class SessionParameterChangeTest {

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(
                BackendWire.authenticationOk(),
                BackendWire.parameterStatus("server_version", "13.0"),
                BackendWire.parameterStatus("client_encoding", "UTF8"),
                BackendWire.parameterStatus("DateStyle", "ISO, MDY"),
                BackendWire.parameterStatus("IntervalStyle", "iso_8601"),
                BackendWire.parameterStatus("standard_conforming_strings", "on"),
                BackendWire.parameterStatus("TimeZone", "UTC"),
                BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        CoreConnection connection =
                new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
        connection.bootstrapSession();
        return connection;
    }

    @Test
    void reportBeforeCommandCompleteBreaksTheConnection() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.parameterStatus("client_encoding", "WIN1251"),
                        BackendWire.commandComplete("SET"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        assertThrows(PgException.class, () -> connection.execute("SET client_encoding TO 'WIN1251'"));
        assertTrue(connection.isBroken(), "the SET's remaining messages are still unread");
    }

    @Test
    void reportBeforeReadyForQueryBreaksTheConnection() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.commandComplete("SET"),
                        BackendWire.parameterStatus("client_encoding", "WIN1251"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        assertThrows(PgException.class, () -> {
            try (PgResultStream rs = connection.execute("SET client_encoding TO 'WIN1251'")) {
                rs.next();
            }
        });
        assertTrue(connection.isBroken());
    }

    @Test
    void standardConformingStringsTurnedOffBreaksTheConnection() {
        // The connect-time refusal of "off" (forceSessionDefaults) has to hold for a later SET too:
        // the SQL lexers would otherwise misread 'It\'s' on this connection from then on.
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.commandComplete("SET"),
                        BackendWire.parameterStatus("standard_conforming_strings", "off"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        PgConnectionException e = assertThrows(PgConnectionException.class, () -> {
            try (PgResultStream rs = connection.execute("SET standard_conforming_strings = off")) {
                rs.next();
            }
        });
        assertTrue(e.getMessage().contains("standard_conforming_strings"), e.getMessage());
        assertTrue(connection.isBroken());
    }

    @Test
    void anAsciiUnsafeClientEncodingBreaksTheConnection() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.commandComplete("SET"),
                        BackendWire.parameterStatus("client_encoding", "SJIS"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        PgException e = assertThrows(PgException.class, () -> {
            try (PgResultStream rs = connection.execute("SET client_encoding TO 'SJIS'")) {
                rs.next();
            }
        });
        assertTrue(e.getMessage().contains("SJIS"), e.getMessage());
        assertTrue(connection.isBroken());
    }
}
