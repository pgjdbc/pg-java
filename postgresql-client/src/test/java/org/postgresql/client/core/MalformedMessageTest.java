package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/** A message the decoder refuses breaks the connection, on every read path. */
class MalformedMessageTest {

    /** A RowDescription claiming one field but carrying none. */
    private static final byte[] TRUNCATED_ROW_DESCRIPTION = {'T', 0, 0, 0, 6, 0, 1};

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(
                BackendWire.authenticationOk(),
                BackendWire.parameterStatus("server_version", "17.0"),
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
    void simpleQueryBreaksTheConnection() {
        MockServer server = new MockServer().onMessage((s, f) -> s.send(TRUNCATED_ROW_DESCRIPTION));
        CoreConnection connection = connect(server);

        assertThrows(PgConnectionException.class, () -> {
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                rs.next();
            }
        });
        assertTrue(connection.isBroken());
        assertFalse(connection.isValid());
    }

    @Test
    void extendedQueryBreaksTheConnection() {
        MockServer server = new MockServer().onMessage((s, f) -> s.send(TRUNCATED_ROW_DESCRIPTION));
        CoreConnection connection = connect(server);

        assertThrows(PgConnectionException.class, () -> {
            try (PgResultStream rs = connection.execute("SELECT $1::int4", List.<Object>of(1))) {
                rs.next();
            }
        });
        assertTrue(connection.isBroken());
    }
}
