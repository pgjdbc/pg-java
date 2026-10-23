package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.Redaction;

class SecretTest {

    @Test
    void ofCopiesSoCallerArrayIsIndependent() {
        char[] caller = {'p', 'w'};
        Secret secret = Secret.of(caller);
        secret.clear();
        // Clearing the secret must not have zeroed the caller's array.
        assertArrayEquals(new char[] {'p', 'w'}, caller);
    }

    @Test
    void clearZeroesAndDisablesAccess() {
        Secret secret = Secret.of(new char[] {'x', 'y'});
        assertFalse(secret.isCleared());
        secret.clear();
        assertTrue(secret.isCleared());
        assertThrows(IllegalStateException.class, secret::chars);
        assertThrows(IllegalStateException.class, secret::toUtf8Bytes);
    }

    @Test
    void clearIsIdempotentAndCloseClears() {
        Secret secret = Secret.copyOf("hunter2");
        secret.close();
        secret.clear(); // no error on second clear
        assertTrue(secret.isCleared());
    }

    @Test
    void toUtf8BytesEncodesCorrectly() {
        // U+00E9 (e with acute) -> two UTF-8 bytes; keep the source ASCII.
        char[] chars = {'c', 'a', 'f', (char) 0x00E9};
        Secret secret = Secret.of(chars);
        assertArrayEquals(new String(chars).getBytes(StandardCharsets.UTF_8), secret.toUtf8Bytes());
    }

    @Test
    void toUtf8BytesLeavesTheSecretIntactAndIsRepeatable() {
        // Zeroing the intermediate encode buffer (N2.4) must not disturb the Secret's own char[].
        char[] chars = {'h', 'u', 'n', 't', (char) 0x00E9};
        Secret secret = Secret.of(chars);
        byte[] expected = new String(chars).getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(expected, secret.toUtf8Bytes());
        assertArrayEquals(chars, secret.chars());
        assertArrayEquals(expected, secret.toUtf8Bytes()); // still correct on a second call
    }

    @Test
    void toStringNeverRevealsSecret() {
        Secret secret = Secret.copyOf("topsecret");
        assertFalse(secret.toString().contains("topsecret"));
        assertTrue(secret.toString().contains(Redaction.REDACTED));
    }

    @Test
    void fromSupplierResolvesAndCopies() {
        char[] backing = {'s', 'u', 'p'};
        Secret secret = Secret.from(() -> backing);
        assertArrayEquals(new char[] {'s', 'u', 'p'}, secret.chars());
    }

    @Test
    void redactsUserinfoPassword() {
        assertEquals(
                "postgresql://user:***@db.example.com:5432/app",
                Redaction.redactUrl("postgresql://user:s3cret@db.example.com:5432/app"));
    }

    @Test
    void redactsPasswordParameters() {
        assertEquals(
                "host=db user=app password=*** sslmode=require",
                Redaction.redactUrl("host=db user=app password=s3cret sslmode=require"));
        assertEquals(
                "postgresql://db/app?user=app&password=***&x=1",
                Redaction.redactUrl("postgresql://db/app?user=app&password=hunter2&x=1"));
    }

    @Test
    void redactsPasswordsWithAwkwardCharacters() {
        for (String password : new String[] {"a/b", "p@ss", "p ss", "q?x", "a\"b"}) {
            String redacted = Redaction.redactUrl("postgresql://user:" + password + "@db.example.com/app");
            assertEquals("postgresql://user:***@db.example.com/app", redacted, password);
        }
        assertEquals(
                "host=h user=u password=*** dbname=d",
                Redaction.redactUrl("host=h user=u password='my secret' dbname=d"));
        assertEquals("host=h password = *** dbname=d", Redaction.redactUrl("host=h password = 'it\\'s' dbname=d"));
        assertEquals("host=h password=***", Redaction.redactUrl("host=h password=a;b"));
    }

    @Test
    void redactUrlWithoutPasswordIsUnchanged() {
        assertEquals(
                "postgresql://user@db.example.com/app", Redaction.redactUrl("postgresql://user@db.example.com/app"));
    }
}
