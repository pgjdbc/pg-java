package com.jackdb.pgjava.core.auth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.PasswordMessage;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class StandardAuthenticatorTest {

    private static PgConnectionConfig config(String password) {
        PgConnectionConfig.Builder builder =
                PgConnectionConfig.builder().host("h").user("app").database("appdb");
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
