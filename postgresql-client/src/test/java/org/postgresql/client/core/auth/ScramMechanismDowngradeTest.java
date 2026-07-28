package org.postgresql.client.core.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ChannelBindingMode;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.Secret;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.SASLInitialResponse;

/**
 * Malicious-server / channel-binding downgrade decisions in {@link ScramMechanism} (N2.7,
 * analysis-002). These pure-unit cases feed crafted SASL mechanism lists and TLS/channel-binding
 * state through {@code begin(...)} via {@link FakeAuthExchange}, asserting that a server which
 * strips or withholds the {@code -PLUS} mechanism cannot silently downgrade a client that demands
 * channel binding, and that {@code prefer} still degrades gracefully. No server is required.
 */
class ScramMechanismDowngradeTest {

    private static final byte[] BINDING = {1, 2, 3, 4, 5, 6, 7, 8};

    private static PgConnectionConfig config(ChannelBindingMode mode) {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .channelBinding(mode)
                .build();
    }

    private static ScramMechanism begin(FakeAuthExchange exchange, List<String> mechanisms) {
        return ScramMechanism.begin(
                new AuthenticationRequest.Sasl(mechanisms), exchange, Secret.of("scram-pass".toCharArray()));
    }

    @Test
    void requireRejectsMechanismStripDowngrade() {
        // Server strips the -PLUS offer while the client demands channel binding: a downgrade attempt.
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.REQUIRE), true, BINDING);
        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> begin(exchange, List.of("SCRAM-SHA-256")));
        assertTrue(e.getMessage().contains("possible downgrade attack"), e.getMessage());
    }

    @Test
    void requireRejectsWhenNotTls() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.REQUIRE), false, null);
        PgAuthenticationException e = assertThrows(
                PgAuthenticationException.class, () -> begin(exchange, List.of("SCRAM-SHA-256", "SCRAM-SHA-256-PLUS")));
        assertTrue(e.getMessage().contains("needs a TLS connection"), e.getMessage());
    }

    @Test
    void requireRejectsWhenNoChannelBindingData() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.REQUIRE), true, null);
        PgAuthenticationException e = assertThrows(
                PgAuthenticationException.class, () -> begin(exchange, List.of("SCRAM-SHA-256", "SCRAM-SHA-256-PLUS")));
        assertTrue(e.getMessage().contains("no tls-server-end-point data"), e.getMessage());
    }

    @Test
    void preferDegradesToPlainWhenServerOffersNoPlus() {
        // TLS and binding data are available, but the server offers only the non-PLUS mechanism:
        // prefer must fall back to plain SCRAM rather than fail. The gs2 header still says "y":
        // the client does support binding, the server just did not offer it. A server that did
        // advertise -PLUS rejects that header, so a stripped offer cannot go unnoticed.
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.PREFER), true, BINDING);
        ScramMechanism scram = begin(exchange, List.of("SCRAM-SHA-256"));

        SASLInitialResponse sent = assertInstanceOf(SASLInitialResponse.class, exchange.sent.get(0));
        assertEquals("SCRAM-SHA-256", sent.mechanism(), "prefer without a -PLUS offer must send plain SCRAM");
        assertEquals("y,,", gs2Header(sent), "the client-first message must claim channel-binding support");
        scram.close();
    }

    @Test
    void preferBindsWhenTheServerOffersPlus() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.PREFER), true, BINDING);
        ScramMechanism scram = begin(exchange, List.of("SCRAM-SHA-256", "SCRAM-SHA-256-PLUS"));

        SASLInitialResponse sent = assertInstanceOf(SASLInitialResponse.class, exchange.sent.get(0));
        assertEquals("SCRAM-SHA-256-PLUS", sent.mechanism());
        assertEquals("p=tls-server-end-point,,", gs2Header(sent));
        scram.close();
    }

    @Test
    void disableSaysTheClientDoesNotSupportBinding() {
        // channelBinding=disable is the one case where "n" is honest: the user opted out, so the
        // client genuinely will not bind on this connection.
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.DISABLE), true, BINDING);
        ScramMechanism scram = begin(exchange, List.of("SCRAM-SHA-256", "SCRAM-SHA-256-PLUS"));

        SASLInitialResponse sent = assertInstanceOf(SASLInitialResponse.class, exchange.sent.get(0));
        assertEquals("SCRAM-SHA-256", sent.mechanism());
        assertEquals("n,,", gs2Header(sent));
        scram.close();
    }

    @Test
    void plaintextConnectionSaysTheClientDoesNotSupportBinding() {
        // No TLS means no binding data to bind to, so "n" is the only truthful flag.
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.PREFER), false, null);
        ScramMechanism scram = begin(exchange, List.of("SCRAM-SHA-256"));

        SASLInitialResponse sent = assertInstanceOf(SASLInitialResponse.class, exchange.sent.get(0));
        assertEquals("n,,", gs2Header(sent));
        scram.close();
    }

    /** The gs2-cbind-flag and authzid fields of a client-first message (everything before {@code n=}). */
    private static String gs2Header(SASLInitialResponse sent) {
        String clientFirst = new String(sent.initialResponse(), StandardCharsets.UTF_8);
        int userField = clientFirst.indexOf("n=");
        assertTrue(userField > 0, clientFirst);
        return clientFirst.substring(0, userField);
    }

    @Test
    void plainExchangeRejectsOnlyPlusOffer() {
        // Not using channel binding, yet the server advertises only -PLUS mechanisms: refuse rather
        // than negotiate a mechanism whose channel binding is not actually in effect.
        FakeAuthExchange exchange = new FakeAuthExchange(config(ChannelBindingMode.DISABLE), false, null);
        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> begin(exchange, List.of("SCRAM-SHA-256-PLUS")));
        assertTrue(e.getMessage().contains("server offered only channel-binding SCRAM mechanisms"), e.getMessage());
    }
}
