package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.Authenticator;
import org.postgresql.client.core.auth.StandardAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/** Out-of-order authentication messages from a peer that should not be trusted to finish the login. */
class StartupAuthSequenceTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .password("scram-pass")
                .build();
    }

    private static void run(MockServer server, PgConnectionConfig config, Authenticator authenticator) {
        WireChannel channel = new WireChannel(server, config.sizeLimits());
        new StartupOrchestrator(channel, config, HostAndPort.of("h"), authenticator, PgConnectionListener.NO_OP).run();
    }

    @Test
    void okInPlaceOfSaslContinueIsRefused() {
        MockServer server = new MockServer()
                .onStartup((s, f) -> s.send(BackendWire.authenticationSasl("SCRAM-SHA-256")))
                .onMessage((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));

        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> run(server, config(), new StandardAuthenticator()));
        assertTrue(e.getMessage().contains("before completing the SCRAM exchange"), e.getMessage());
    }

    @Test
    void readyForQueryWithoutAuthenticationIsRefused() {
        MockServer server = new MockServer()
                .onStartup((s, f) ->
                        s.send(BackendWire.parameterStatus("server_version", "17.0"), BackendWire.readyForQuery('I')));

        PgConnectionException e =
                assertThrows(PgConnectionException.class, () -> run(server, config(), new StandardAuthenticator()));
        assertTrue(e.getMessage().contains("expected authentication request"), e.getMessage());
    }

    @Test
    void skippedAuthenticationCannotBypassRequireAuth() {
        // require_auth and channelBinding=require are checked in the AuthenticationOk arm; a peer
        // that never sends one must not get past them by going straight to ReadyForQuery.
        PgConnectionConfig requireScram = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .requireAuth(RequireAuth.fromString("scram-sha-256"))
                .channelBinding(ChannelBindingMode.REQUIRE)
                .build();
        MockServer server = new MockServer().onStartup((s, f) -> s.send(BackendWire.readyForQuery('I')));

        assertThrows(PgConnectionException.class, () -> run(server, requireScram, new StandardAuthenticator()));
    }

    @Test
    void backendKeyDataBeforeAuthenticationIsRefused() {
        MockServer server = new MockServer()
                .onStartup((s, f) -> s.send(
                        BackendWire.backendKeyData(1, 2),
                        BackendWire.authenticationOk(),
                        BackendWire.readyForQuery('I')));

        assertThrows(PgConnectionException.class, () -> run(server, config(), new StandardAuthenticator()));
    }
}
