package org.postgresql.client.core.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.Secret;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.SASLInitialResponse;

/**
 * The SCRAM secret is driver-owned and must be zeroed on every exit, including a failed login (which
 * never reaches the SASL final message). Regression coverage for N2.8 (analysis-003 S1/S2).
 */
class ScramMechanismSecretTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
    }

    @Test
    void closeZeroesTheDriverOwnedSecret() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
        Secret secret = Secret.of("scram-pass".toCharArray());
        ScramMechanism scram =
                ScramMechanism.begin(new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256")), exchange, secret);

        assertInstanceOf(SASLInitialResponse.class, exchange.sent.get(0));
        // finish() no longer zeroes the secret; it survives until cleanup() -> close().
        assertFalse(secret.isCleared(), "the secret must survive until the exchange is closed");

        scram.close();
        assertTrue(secret.isCleared(), "close() must zero the driver-owned secret");
    }

    @Test
    void beginZeroesTheSecretWhenItThrows() {
        // Only a -PLUS mechanism offered without TLS: nonPlus() rejects it, so begin() throws
        // mid-setup, before any instance escapes to own the secret.
        FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
        Secret secret = Secret.of("scram-pass".toCharArray());

        assertThrows(
                PgAuthenticationException.class,
                () -> ScramMechanism.begin(
                        new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256-PLUS")), exchange, secret));
        assertTrue(secret.isCleared(), "begin() must zero the secret it owns when it throws");
    }
}
