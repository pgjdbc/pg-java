package com.jackdb.pgjava.core.auth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.PasswordMessage;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class StandardAuthenticatorTest {

    private static PgConnectionConfig config(String password) {
        PgConnectionConfig.Builder builder = PgConnectionConfig.builder().host("h").user("app").database("appdb");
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
        assertThrows(
                PgAuthenticationException.class,
                () -> new StandardAuthenticator().handle(new AuthenticationRequest.CleartextPassword(), exchange));
    }
}
