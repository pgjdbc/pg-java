package org.postgresql.client.core.auth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.PasswordMessage;

class StandardAuthenticatorTest {

    private static PgConnectionConfig config(String password) {
        PgConnectionConfig.Builder builder =
                PgConnectionConfig.builder().host("h").user("app").database("appdb");
        // These pin the mechanics of the cleartext and MD5 responses, not the policy about
        // sending them: opt in so the credential is actually produced (N2.9 gates it otherwise).
        builder.allowUnencryptedPasswordAuth(true);
        if (password != null) {
            builder.password(password);
        }
        return builder.build();
    }

    @Test
    void cleartextSendsPasswordAsUtf8() {
        FakeAuthExchange exchange = new FakeAuthExchange(config("s3cr3t"), false, null);
        new StandardAuthenticator().handle(new AuthenticationRequest.CleartextPassword(), exchange);

        assertEquals(1, exchange.sent.size());
        PasswordMessage message = assertInstanceOf(PasswordMessage.class, exchange.sent.get(0));
        assertArrayEquals("s3cr3t".getBytes(StandardCharsets.UTF_8), message.password());
    }

    @Test
    void cleartextWithoutPasswordFails() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(null), false, null);
        assertThrows(PgAuthenticationException.class, () -> new StandardAuthenticator()
                .handle(new AuthenticationRequest.CleartextPassword(), exchange));
    }

    @Test
    void md5ResponseIsWellFormed() {
        FakeAuthExchange exchange = new FakeAuthExchange(config("secret"), false, null);
        byte[] salt = {1, 2, 3, 4};
        new StandardAuthenticator().handle(new AuthenticationRequest.Md5Password(salt), exchange);

        PasswordMessage message = assertInstanceOf(PasswordMessage.class, exchange.sent.get(0));
        String response = new String(message.password(), StandardCharsets.US_ASCII);
        assertEquals(35, response.length()); // "md5" + 32 hex chars
        assertEquals("md5", response.substring(0, 3));
        assertTrue(response.substring(3).matches("[0-9a-f]{32}"), response);
    }

    @Test
    void cleartextOverPlaintextWarns() {
        String warning =
                StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.CLEARTEXT, false, "db.example.com", 5432);
        assertTrue(warning != null && warning.contains("the password itself"), String.valueOf(warning));
        assertTrue(warning.contains("db.example.com:5432"), warning);
        assertTrue(warning.contains("require_auth=!password,!md5"), warning);
        assertTrue(warning.contains("verify-full"), warning);
    }

    @Test
    void md5OverPlaintextWarns() {
        String warning =
                StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.MD5, false, "db.example.com", 5432);
        assertTrue(warning != null && warning.contains("offline-crackable"), String.valueOf(warning));
    }

    @Test
    void noDisclosureWarningOverTls() {
        assertNull(StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.CLEARTEXT, true, "db", 5432));
        assertNull(StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.MD5, true, "db", 5432));
    }

    @Test
    void noDisclosureWarningOverUnixSocket() {
        assertNull(StandardAuthenticator.passwordOverPlaintextWarning(
                AuthMethod.CLEARTEXT, false, "/var/run/postgresql", 5432));
        assertNull(StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.CLEARTEXT, false, "", 5432));
        assertNull(StandardAuthenticator.passwordOverPlaintextWarning(AuthMethod.CLEARTEXT, false, null, 5432));
    }

    @Test
    void md5IsDeterministicAndSaltDependent() {
        byte[] saltA = {1, 2, 3, 4};
        byte[] saltB = {4, 3, 2, 1};
        assertEquals(md5(saltA), md5(saltA));
        assertNotEquals(md5(saltA), md5(saltB));
    }

    private static String md5(byte[] salt) {
        FakeAuthExchange exchange = new FakeAuthExchange(config("secret"), false, null);
        new StandardAuthenticator().handle(new AuthenticationRequest.Md5Password(salt), exchange);
        return new String(((PasswordMessage) exchange.sent.get(0)).password(), StandardCharsets.US_ASCII);
    }
}
