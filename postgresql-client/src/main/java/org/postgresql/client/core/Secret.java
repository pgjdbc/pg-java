package org.postgresql.client.core;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.Redaction;

/**
 * A clearable secret (such as a password) held as a {@code char[]} so the driver can
 * zero its own copy after use (ADR-0010).
 *
 * <p>Construct from a {@code char[]} (copied), a {@link Supplier}, or a {@code String}
 * (the caller's immutable {@code String} cannot be erased; prefer {@code char[]}).
 * {@link #clear()} fills the backing array with zeros; {@link #toString()} never
 * reveals the value. This makes no promise that the heap never transiently holds the
 * secret; it minimizes lifetime and exposure.
 */
public final class Secret implements AutoCloseable {

    private char @Nullable [] value;

    private Secret(char[] value) {
        this.value = value;
    }

    /** Wraps a copy of {@code chars}; the caller keeps ownership of its own array. */
    public static Secret of(char[] chars) {
        return new Secret(chars.clone());
    }

    /** Resolves a secret from a supplier (for example a credentials provider). */
    public static Secret from(Supplier<char[]> supplier) {
        return new Secret(supplier.get().clone());
    }

    /**
     * Copies a {@code String} into a clearable secret. The original {@code String}
     * remains in the heap and cannot be cleared; this exists for the JDBC boundary
     * where a {@code String} password is unavoidable (ADR-0010).
     */
    public static Secret copyOf(String password) {
        return new Secret(password.toCharArray());
    }

    /** The secret characters. Callers must not retain the returned array. */
    public char[] chars() {
        requireNotCleared();
        return Objects.requireNonNull(value, "a non-cleared secret holds its characters");
    }

    /** A freshly encoded UTF-8 byte copy of the secret; the caller clears it after use. */
    public byte[] toUtf8Bytes() {
        requireNotCleared();
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(value));
        byte[] out = new byte[encoded.remaining()];
        encoded.get(out);
        if (encoded.hasArray()) {
            // Zero the driver-owned intermediate that also held the plaintext (ADR-0010).
            Arrays.fill(encoded.array(), (byte) 0);
        }
        return out;
    }

    /** Zeros the backing array; idempotent. After this the secret is unusable. */
    public void clear() {
        if (value != null) {
            Arrays.fill(value, '\0');
            value = null;
        }
    }

    public boolean isCleared() {
        return value == null;
    }

    @Override
    public void close() {
        clear();
    }

    @Override
    public String toString() {
        return "Secret{" + Redaction.REDACTED + "}";
    }

    private void requireNotCleared() {
        if (value == null) {
            throw new IllegalStateException("secret has been cleared");
        }
    }
}
