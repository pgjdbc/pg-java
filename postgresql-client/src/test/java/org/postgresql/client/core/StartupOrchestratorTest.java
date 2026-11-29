package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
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
    void aLongMessageBeforeAuthenticationIsRefused() {
        String longText = "x".repeat(40_000);
        MockServer server = new MockServer().onStartup((s, frame) -> s.send(BackendWire.noticeResponse(longText)));
        PgConnectionException e = assertThrows(PgConnectionException.class, () -> run(server, config()));
        assertTrue(e.getMessage().contains("exceeds max message length 30000"), e.getMessage());
    }

    @Test
    void aLongMessageAfterAuthenticationIsAccepted() {
        String longValue = "x".repeat(40_000);
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(
                        BackendWire.authenticationOk(),
                        BackendWire.parameterStatus("long_setting", longValue),
                        BackendWire.readyForQuery('I')));
        assertEquals(longValue, run(server, config()).parameters().get("long_setting"));
    }

    @Test
    void endlessStartupMessagesAreRefused() {
        byte[][] notices = new byte[10_000][];
        java.util.Arrays.fill(notices, BackendWire.noticeResponse("still here"));
        MockServer server = new MockServer().onStartup((s, frame) -> s.send(notices));
        PgConnectionException e = assertThrows(PgConnectionException.class, () -> run(server, config()));
        assertTrue(e.getMessage().contains("messages during startup"), e.getMessage());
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
    void negotiationCanOnlyGoDown() {
        // The driver asks for 3.2 and sends no protocol options, so a reply naming 3.2 or above, or
        // anything but major version 3, is not a negotiation the server could legitimately make.
        PgConnectionConfig latest = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .protocolVersionPolicy(ProtocolVersionPolicy.LATEST)
                .build();
        // Whole version codes, as servers send them: 3.2, 3.3, 3.99, 4.0, and a bare minor 1.
        for (int code : new int[] {ProtocolConstants.PROTOCOL_3_2, 196611, 196707, 4 << 16, 1, -1}) {
            MockServer server = new MockServer()
                    .onStartup((s, frame) -> s.send(
                            BackendWire.negotiateProtocolVersionCode(code),
                            BackendWire.authenticationOk(),
                            BackendWire.readyForQuery('I')));
            assertThrows(PgConnectionException.class, () -> run(server, latest), Integer.toString(code));
        }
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

    /**
     * A server too old for NegotiateProtocolVersion (pre-9.3) refuses an unknown minor version with
     * a FATAL 0A000 and closes the connection. Under {@code latest} that must surface as the
     * internal downgrade signal, which PgConnections answers by reconnecting at 3.0 -- not as a
     * connect failure, which is what PostgreSQL 9.1 and 9.2 produced before this landed.
     */
    @Test
    void preNegotiationServerRefusalSignalsADowngrade() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(BackendWire.errorResponse(
                        "FATAL", "0A000", "unsupported frontend protocol 3.2: server supports 1.0 to 3.0")));
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .protocolVersionPolicy(ProtocolVersionPolicy.LATEST)
                .build();
        PgException failure = assertThrows(PgException.class, () -> run(server, config));
        assertEquals(
                "ProtocolVersionUnsupportedException",
                failure.getClass().getSimpleName(),
                "latest must signal a downgrade, not a plain connect failure");
    }

    /** An explicit protocolVersion=3.2 is not a request to downgrade: the refusal stands. */
    @Test
    void explicitThreeTwoDoesNotSignalADowngrade() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(BackendWire.errorResponse(
                        "FATAL", "0A000", "unsupported frontend protocol 3.2: server supports 1.0 to 3.0")));
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .protocolVersionPolicy(ProtocolVersionPolicy.V3_2)
                .build();
        PgException failure = assertThrows(PgException.class, () -> run(server, config));
        assertEquals(
                "PgConnectionException",
                failure.getClass().getSimpleName(),
                "an explicit 3.2 must fail closed, so no downgrade is attempted");
    }

    /**
     * A 0A000 raised after the server DID offer a downgrade is an ordinary startup failure: we are
     * already speaking the version it named, so retrying at 3.0 would only lose the real error.
     */
    @Test
    void refusalAfterNegotiationIsAnOrdinaryFailure() {
        MockServer server = new MockServer()
                .onStartup((s, frame) -> s.send(
                        BackendWire.negotiateProtocolVersion(0),
                        BackendWire.errorResponse("FATAL", "0A000", "something else entirely")));
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .protocolVersionPolicy(ProtocolVersionPolicy.LATEST)
                .build();
        PgException failure = assertThrows(PgException.class, () -> run(server, config));
        assertEquals("PgConnectionException", failure.getClass().getSimpleName());
    }
}
