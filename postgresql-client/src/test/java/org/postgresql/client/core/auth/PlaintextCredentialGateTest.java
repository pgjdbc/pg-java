package org.postgresql.client.core.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.PasswordMessage;

/**
 * The driver does not hand a password-derived credential to an unencrypted channel (N2.9, audit
 * H-1). The gate is on the disclosure rather than on the transport, which is what makes it
 * affordable: a server that asks for SCRAM is unaffected, because no password crosses the wire, and
 * a local Unix socket is unaffected, because there is no network to observe. What it refuses is the
 * case where the peer -- which is also the party that chose the method -- would have received a
 * password or an offline-crackable digest in the clear.
 */
class PlaintextCredentialGateTest {

    private static PgConnectionConfig config(boolean allowUnencrypted) {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .password("s3cret")
                .allowUnencryptedPasswordAuth(allowUnencrypted)
                .build();
    }

    private static void authenticate(AuthenticationRequest request, FakeAuthExchange exchange) {
        new StandardAuthenticator().handle(request, exchange);
    }

    @Test
    void cleartextOverPlaintextIsRefused() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(false), false, null);

        PgAuthenticationException e = assertThrows(
                PgAuthenticationException.class,
                () -> authenticate(new AuthenticationRequest.CleartextPassword(), exchange));

        assertTrue(e.getMessage().contains("refusing password authentication"), e.getMessage());
        assertTrue(exchange.sent.isEmpty(), "nothing may go out: the refusal precedes the disclosure");
    }

    @Test
    void md5OverPlaintextIsRefused() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(false), false, null);

        PgAuthenticationException e = assertThrows(
                PgAuthenticationException.class,
                () -> authenticate(new AuthenticationRequest.Md5Password(new byte[] {1, 2, 3, 4}), exchange));

        assertTrue(e.getMessage().contains("refusing md5 authentication"), e.getMessage());
        assertTrue(exchange.sent.isEmpty(), "an MD5 digest is offline-crackable; it must not go out either");
    }

    @Test
    void tlsIsUnaffected() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(false), true, null);
        authenticate(new AuthenticationRequest.CleartextPassword(), exchange);
        assertInstanceOf(PasswordMessage.class, exchange.sent.get(0));
    }

    @Test
    void aUnixSocketIsUnaffected() {
        // FakeAuthExchange reports a TCP host, so drive the message builder directly: an empty or
        // absolute host is the Unix-socket shape, and there is no network to observe on one.
        assertEquals(
                null,
                StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.CLEARTEXT, false, "/var/run/pg", 5432));
        assertEquals(null, StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.CLEARTEXT, false, "", 5432));
    }

    @Test
    void theOptOutRestoresTheLibpqBehavior() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(true), false, null);
        authenticate(new AuthenticationRequest.CleartextPassword(), exchange);
        assertInstanceOf(PasswordMessage.class, exchange.sent.get(0), "opting in must send it, with a warning");
    }

    @Test
    void theRefusalSaysHowToProceed() {
        // A refusal that does not say what to do instead just gets worked around with the first
        // thing that makes it stop, which here would be sslmode=disable.
        String message = StandardAuthenticator.passwordOverPlaintextRefusal(AuthMethod.CLEARTEXT, "db", 5432);
        assertTrue(message.contains("sslmode=verify-full"), message);
        assertTrue(message.contains("scram-sha-256"), message);
        assertTrue(message.contains("allowUnencryptedPasswordAuth=true"), message);
    }
}
