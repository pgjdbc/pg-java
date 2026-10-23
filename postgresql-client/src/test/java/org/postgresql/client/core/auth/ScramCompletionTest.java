package org.postgresql.client.core.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.SASLInitialResponse;
import org.postgresql.client.protocol.message.SASLResponse;

/**
 * An {@code AuthenticationOk} is accepted only once the SCRAM exchange has verified the server
 * signature; a peer that skips {@code AuthenticationSASLFinal} has not proven it knows the password.
 */
class ScramCompletionTest {

    private static final String PASSWORD = "scram-pass";
    private static final byte[] SALT = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final int ITERATIONS = 4096;

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .password(PASSWORD)
                .build();
    }

    @Test
    void okAfterClientFirstIsRefused() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
        StandardAuthenticator auth = new StandardAuthenticator();
        auth.handle(new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256")), exchange);

        PgAuthenticationException e = assertThrows(PgAuthenticationException.class, auth::authenticationOk);
        assertTrue(e.getMessage().contains("SCRAM"), e.getMessage());
    }

    @Test
    void okAfterClientFinalIsRefused() {
        FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
        StandardAuthenticator auth = new StandardAuthenticator();
        auth.handle(new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256")), exchange);
        auth.handle(new AuthenticationRequest.SaslContinue(serverFirst(clientFirstBare(exchange))), exchange);
        assertInstanceOf(SASLResponse.class, exchange.sent.get(1));

        assertThrows(PgAuthenticationException.class, auth::authenticationOk);
    }

    @Test
    void okAfterVerifiedServerFinalIsAccepted() throws GeneralSecurityException {
        FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
        StandardAuthenticator auth = new StandardAuthenticator();
        auth.handle(new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256")), exchange);
        String clientFirstBare = clientFirstBare(exchange);
        String serverFirst = new String(serverFirst(clientFirstBare), StandardCharsets.UTF_8);
        auth.handle(new AuthenticationRequest.SaslContinue(serverFirst.getBytes(StandardCharsets.UTF_8)), exchange);
        String clientFinal = new String(((SASLResponse) exchange.sent.get(1)).data(), StandardCharsets.UTF_8);
        String withoutProof = clientFinal.substring(0, clientFinal.indexOf(",p="));
        byte[] signature = serverSignature(clientFirstBare + "," + serverFirst + "," + withoutProof);
        auth.handle(
                new AuthenticationRequest.SaslFinal(
                        ("v=" + Base64.getEncoder().encodeToString(signature)).getBytes(StandardCharsets.UTF_8)),
                exchange);

        assertDoesNotThrow(auth::authenticationOk);
    }

    @Test
    void okWithoutAnyExchangeIsAccepted() {
        // Trust, cleartext and MD5 have no server proof to wait for.
        assertDoesNotThrow(new StandardAuthenticator()::authenticationOk);
    }

    @Test
    void malformedServerFirstIsAnAuthenticationFailure() {
        for (String tail : new String[] {",s=***,i=4096", ",s=MDEyMw==,i=0", ",s=MDEyMw==,i=-1"}) {
            FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
            StandardAuthenticator auth = new StandardAuthenticator();
            auth.handle(new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256")), exchange);
            String bare = clientFirstBare(exchange);
            byte[] serverFirst =
                    ("r=" + bare.substring(bare.indexOf("r=") + 2) + "srv" + tail).getBytes(StandardCharsets.UTF_8);

            assertThrows(
                    PgAuthenticationException.class,
                    () -> auth.handle(new AuthenticationRequest.SaslContinue(serverFirst), exchange),
                    tail);
        }
    }

    @Test
    void secondSaslRequestIsRefusedAndTheFirstSecretStillZeroed() {
        List<char[]> issued = new ArrayList<>();
        StandardAuthenticator auth = new StandardAuthenticator(context -> {
            char[] token = "token-pass".toCharArray();
            issued.add(token);
            return token.clone();
        });
        FakeAuthExchange exchange = new FakeAuthExchange(config(), false, null);
        AuthenticationRequest.Sasl sasl = new AuthenticationRequest.Sasl(List.of("SCRAM-SHA-256"));
        auth.handle(sasl, exchange);

        PgAuthenticationException e = assertThrows(PgAuthenticationException.class, () -> auth.handle(sasl, exchange));
        assertTrue(e.getMessage().contains("restarted"), e.getMessage());
        assertEquals(1, issued.size(), "the provider must not be asked for a second secret");
        assertEquals(1, exchange.sent.size());
    }

    private static String clientFirstBare(FakeAuthExchange exchange) {
        SASLInitialResponse first = (SASLInitialResponse) exchange.sent.get(0);
        String message = new String(first.initialResponse(), StandardCharsets.UTF_8);
        // Strip the gs2 header ("n,," or "y,,").
        return message.substring(message.indexOf(",,") + 2);
    }

    private static byte[] serverFirst(String clientFirstBare) {
        String clientNonce = clientFirstBare.substring(clientFirstBare.indexOf("r=") + 2);
        return ("r=" + clientNonce + "srvnonce,s=" + Base64.getEncoder().encodeToString(SALT) + ",i=" + ITERATIONS)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] serverSignature(String authMessage) throws GeneralSecurityException {
        SecretKeyFactory pbkdf2 = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] salted = pbkdf2.generateSecret(new PBEKeySpec(PASSWORD.toCharArray(), SALT, ITERATIONS, 256))
                .getEncoded();
        byte[] serverKey = hmac(salted, "Server Key".getBytes(StandardCharsets.US_ASCII));
        return hmac(serverKey, authMessage.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }
}
