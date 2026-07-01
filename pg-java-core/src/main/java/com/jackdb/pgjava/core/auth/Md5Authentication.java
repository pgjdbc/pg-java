package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.PgAuthenticationException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Computes the PostgreSQL MD5 password response (the historical {@code AuthenticationMD5Password}
 * flow). The response is
 *
 * <pre>"md5" + md5_hex( md5_hex(password || username) || salt )</pre>
 *
 * where {@code ||} is byte concatenation and {@code md5_hex} is the lowercase hex encoding of an
 * MD5 digest. MD5 is deprecated by the server; deployments can refuse it via the require_auth
 * policy. Intermediate buffers are zeroed after use (ADR-0010).
 */
final class Md5Authentication {

    private Md5Authentication() {}

    /** The {@code "md5..."} response bytes for a password, username, and 4-byte salt. */
    static byte[] encode(byte[] password, byte[] username, byte[] salt) {
        byte[] passwordAndUser = concat(password, username);
        byte[] inner = md5Hex(passwordAndUser);
        Arrays.fill(passwordAndUser, (byte) 0); // holds the cleartext password; zero it promptly
        byte[] innerWithSalt = concat(inner, salt);
        byte[] outer = md5Hex(innerWithSalt);
        Arrays.fill(inner, (byte) 0);
        Arrays.fill(innerWithSalt, (byte) 0);

        byte[] result = new byte[3 + outer.length];
        result[0] = 'm';
        result[1] = 'd';
        result[2] = '5';
        System.arraycopy(outer, 0, result, 3, outer.length);
        Arrays.fill(outer, (byte) 0);
        return result;
    }

    private static byte[] md5Hex(byte[] data) {
        MessageDigest md5;
        try {
            md5 = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new PgAuthenticationException("MD5 is not available in this JVM", e);
        }
        byte[] digest = md5.digest(data);
        byte[] hex = toLowerHex(digest);
        Arrays.fill(digest, (byte) 0);
        return hex;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] toLowerHex(byte[] bytes) {
        byte[] hex = new byte[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = HEX[v >>> 4];
            hex[i * 2 + 1] = HEX[v & 0x0F];
        }
        return hex;
    }

    private static final byte[] HEX = "0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
}
