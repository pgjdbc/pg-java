package org.postgresql.client.core.auth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.PasswordMessage;
import org.postgresql.client.protocol.message.SASLInitialResponse;

/** Covers {@link StandardAuthenticator} when credentials come from an {@link AuthenticationProvider}. */
class StandardAuthenticatorProviderTest {

    private static PgConnectionConfig config(String password) {
        PgConnectionConfig.Builder builder =
                PgConnectionConfig.builder().host("h").user("app").database("appdb");
        // The credential seam is what is under test here, not the plaintext-disclosure gate.
        builder.allowUnencryptedPasswordAuth(true);
        if (password != null) {
            builder.password(password);
        }
        return builder.build();
    }

    /** Records the context it is handed and returns a configurable secret (or {@code null}). */
    private static final class RecordingProvider implements AuthenticationProvider {
        AuthenticationContext seen;
        char[] returned;
        private final char[] secret;

        RecordingProvider(String secret) {
            this.secret = secret == null ? null : secret.toCharArray();
        }

        @Override
        public char[] getPassword(AuthenticationContext context) {
            seen = context;
            returned = secret == null ? null : secret.clone();
            return returned;
        }
    }

    @Test
    void providerSuppliesCleartextSecretWithoutAConfiguredPassword() {
        RecordingProvider provider = new RecordingProvider("iam-token");
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), true, null);
        new StandardAuthenticator(provider).handle(new AuthenticationRequest.CleartextPassword(), exchange);

        PasswordMessage message = assertInstanceOf(PasswordMessage.class, exchange.sent.get(0));
        assertArrayEquals("iam-token".getBytes(StandardCharsets.UTF_8), message.password());
    }

    @Test
    void providerReceivesMechanismAndTarget() {
        RecordingProvider provider = new RecordingProvider("tok");
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), true, null);
        new StandardAuthenticator(provider).handle(new AuthenticationRequest.CleartextPassword(), exchange);

        AuthenticationContext ctx = provider.seen;
        assertNotNull(ctx);
        assertEquals(AuthMethod.CLEARTEXT, ctx.method());
        assertEquals("app", ctx.user());
        assertEquals("test-host", ctx.host());
        assertEquals(5432, ctx.port());
        assertEquals("appdb", ctx.database());
        assertTrue(ctx.isTls());
    }

    @Test
    void providerSeesMd5MechanismAndDrivesTheHash() {
        // The provider is told the mechanism is MD5, and its secret (not the absent config password)
        // produces a hash identical to using that same secret as a static password.
        FakeAuthExchange viaProvider = new FakeAuthExchange(config(null), false, null);
        RecordingProvider provider = new RecordingProvider("secret");
        new StandardAuthenticator(provider)
                .handle(new AuthenticationRequest.Md5Password(new byte[] {1, 2, 3, 4}), viaProvider);
        assertEquals(AuthMethod.MD5, provider.seen.method());

        FakeAuthExchange viaConfig = new FakeAuthExchange(config("secret"), false, null);
        new StandardAuthenticator().handle(new AuthenticationRequest.Md5Password(new byte[] {1, 2, 3, 4}), viaConfig);

        assertArrayEquals(
                ((PasswordMessage) viaConfig.sent.get(0)).password(),
                ((PasswordMessage) viaProvider.sent.get(0)).password());
    }

    @Test
    void providerMayRejectTheMechanism() {
        AuthenticationProvider rejecting = ctx -> {
            throw new PgAuthenticationException("mechanism " + ctx.method().token() + " not allowed");
        };
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), false, null);
        assertThrows(PgAuthenticationException.class, () -> new StandardAuthenticator(rejecting)
                .handle(new AuthenticationRequest.CleartextPassword(), exchange));
    }

    @Test
    void providerReturningNullFails() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), false, null);
        assertThrows(PgAuthenticationException.class, () -> new StandardAuthenticator(new RecordingProvider(null))
                .handle(new AuthenticationRequest.CleartextPassword(), exchange));
    }

    @Test
    void mintedSecretArrayIsZeroedAfterUse() {
        RecordingProvider provider = new RecordingProvider("wipe-me");
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), true, null);
        new StandardAuthenticator(provider).handle(new AuthenticationRequest.CleartextPassword(), exchange);

        // The driver takes ownership of the returned array and zeroes it (ADR-0010).
        assertArrayEquals(new char[provider.returned.length], provider.returned);
    }

    @Test
    void providerIsConsultedForScram() {
        RecordingProvider provider = new RecordingProvider("scram-pass");
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), false, null);
        new StandardAuthenticator(provider).handle(new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256")), exchange);

        assertEquals(AuthMethod.SCRAM, provider.seen.method());
        assertInstanceOf(SASLInitialResponse.class, exchange.sent.get(0));
    }

    @Test
    void configuredPasswordIsUsedWhenNoProviderIsSet() {
        // Regression: the default authenticator still authenticates with the configured password.
        FakeAuthExchange exchange = new FakeAuthExchange(config("plain"), false, null);
        new StandardAuthenticator().handle(new AuthenticationRequest.CleartextPassword(), exchange);
        assertArrayEquals(
                "plain".getBytes(StandardCharsets.UTF_8), ((PasswordMessage) exchange.sent.get(0)).password());
    }
}
