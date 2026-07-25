package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;
import org.postgresql.client.protocol.message.TransactionStatus;

class StartupOrchestratorTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .applicationName("svc")
                .build();
    }

    private static StartupResult run(MockServer server, PgConnectionConfig config) {
        WireChannel channel = new WireChannel(server, config.sizeLimits());
        return new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
    }

    /** Decodes the StartupMessage parameters the client sent to the server. */
    private static Map<String, String> sentStartupParameters(MockServer server) {
        FrameReader reader = new FrameReader();
        reader.feed(server.received());
        Frame frame = reader.nextTypelessFrame();
        PgReadBuffer payload = frame.payloadReader();
        payload.readInt(); // protocol version
        Map<String, String> params = new LinkedHashMap<>();
        String name;
        while (!(name = payload.readCString()).isEmpty()) {
            params.put(name, payload.readCString());
        }
        return params;
    }

    @Test
    void trustStartupAccumulatesSessionState() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(
                        BackendWire.authenticationOk(),
                        BackendWire.parameterStatus("server_version_num", "180000"),
                        BackendWire.parameterStatus("client_encoding", "UTF8"),
                        BackendWire.backendKeyData(42, 99),
                        BackendWire.readyForQuery('I')));

        StartupResult result = run(server, config());

        assertEquals("180000", result.parameters().get("server_version_num"));
        assertEquals(42, result.backendKeyData().processId());
        assertEquals(ProtocolConstants.PROTOCOL_3_0, result.negotiatedProtocolVersion());
        assertEquals(TransactionStatus.IDLE, result.transactionStatus());
        assertEquals(18, result.serverVersion().major());
        assertTrue(result.capabilities().supportsScram());

        Map<String, String> sent = sentStartupParameters(server);
        assertEquals("app", sent.get("user"));
        assertEquals("appdb", sent.get("database"));
        assertEquals("svc", sent.get("application_name"));
        assertEquals("UTF8", sent.get("client_encoding"));
        assertEquals("ISO", sent.get("DateStyle"));
    }

    @Test
    void fatalAuthErrorMapsToAuthenticationException() {
        MockServer server = new MockServer()
                .onStartup((s, frame) ->
                        s.send(BackendWire.errorResponse("FATAL", "28P01", "password authentication failed")));
        PgAuthenticationException e = assertThrows(PgAuthenticationException.class, () -> run(server, config()));
        assertEquals("28P01", e.sqlState());
    }

    @Test
    void fatalNonAuthErrorMapsToConnectionException() {
        MockServer server = new MockServer()
                .onStartup((s, frame) ->
                        s.send(BackendWire.errorResponse("FATAL", "3D000", "database \"appdb\" does not exist")));
        PgConnectionException e = assertThrows(PgConnectionException.class, () -> run(server, config()));
        assertEquals("3D000", e.sqlState());
    }

    @Test
    void credentialRequestFailsUnderTrust() {
        MockServer server =
                new MockServer().onStartup((s, frame) -> s.send(BackendWire.authenticationCleartextPassword()));
        assertThrows(PgAuthenticationException.class, () -> run(server, config()));
    }

    private static PgConnectionConfig channelBindingRequireConfig() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .channelBinding(ChannelBindingMode.REQUIRE)
                .build();
    }

    @Test
    void channelBindingRequireRejectsMd5Request() {
        // An md5 exchange can never be channel-bound, so require must fail closed before
        // any credential is sent (the possible-downgrade case on pre-SCRAM servers).
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(BackendWire.authenticationMd5Password(new byte[] {1, 2, 3, 4})));
        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> run(server, channelBindingRequireConfig()));
        assertTrue(e.getMessage().contains("channelBinding=require"), e.getMessage());
    }

    @Test
    void channelBindingRequireRejectsCleartextRequest() {
        MockServer server =
                new MockServer().onStartup((s, frame) -> s.send(BackendWire.authenticationCleartextPassword()));
        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> run(server, channelBindingRequireConfig()));
        assertTrue(e.getMessage().contains("channelBinding=require"), e.getMessage());
    }

    @Test
    void channelBindingRequireRejectsTrustOk() {
        // Trust (no authentication at all) also cannot satisfy require, matching libpq.
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> run(server, channelBindingRequireConfig()));
        assertTrue(e.getMessage().contains("channelBinding=require"), e.getMessage());
    }

    @Test
    void serverCloseDuringStartupFails() {
        MockServer server = new MockServer(); // sends nothing
        assertThrows(PgConnectionException.class, () -> run(server, config()));
    }

    @Test
    void negotiateProtocolVersionAcceptedWhenLatest() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(
                        BackendWire.negotiateProtocolVersion(0),
                        BackendWire.authenticationOk(),
                        BackendWire.readyForQuery('I')));

        PgConnectionConfig latest = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .protocolVersionPolicy(ProtocolVersionPolicy.LATEST)
                .build();

        StartupResult result = run(server, latest);
        assertEquals(ProtocolConstants.PROTOCOL_3_0, result.negotiatedProtocolVersion());
    }

    @Test
    void negotiateProtocolVersionRejectedWhenStrict() {
        MockServer server = new MockServer().onStartup((s, frame) -> s.send(BackendWire.negotiateProtocolVersion(0)));

        PgConnectionConfig strict = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .protocolVersionPolicy(ProtocolVersionPolicy.V3_2)
                .build();

        assertThrows(PgConnectionException.class, () -> run(server, strict));
    }
}
