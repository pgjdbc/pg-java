package org.postgresql.client.core.codec;

import java.time.DateTimeException;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.BinaryNumbers;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * A base {@link Codec} for the common text-first case: it converts the wire slice to a String in
 * the session encoding and delegates to {@link #decodeText}, and encodes via {@link #encodeText}.
 * Binary decoding throws until a subtype overrides {@link #decodeBinary} (the simple-query path
 * is text-only; binary support arrives with the extended protocol in Phase 11).
 *
 * @param <T> the natural Java type
 */
@Experimental
public abstract class AbstractCodec<T> implements Codec<T> {

    private final Class<T> javaType;
    private final int[] oids;

    protected AbstractCodec(Class<T> javaType, int... oids) {
        this.javaType = javaType;
        this.oids = oids.clone();
    }

    @Override
    public final Class<T> javaType() {
        return javaType;
    }

    @Override
    public final int[] oids() {
        return oids.clone();
    }

    @Override
    public final int primaryOid() {
        return oids.length > 0 ? oids[0] : org.postgresql.client.protocol.Oids.UNSPECIFIED;
    }

    @Override
    public final T decode(ByteSlice value, int formatCode, CodecContext context) {
        try {
            if (formatCode == ProtocolConstants.FORMAT_BINARY) {
                return decodeBinary(value, context);
            }
            return decodeText(asText(value, context), context);
        } catch (IllegalArgumentException | IndexOutOfBoundsException | DateTimeException | ArithmeticException e) {
            throw malformedValue(javaType, e);
        }
    }

    /**
     * The value bytes come from the server, so a parser that rejects them (UUID.fromString,
     * BigDecimal, java.time, a slice bound) is reporting malformed server data, which callers
     * branching on the PgException hierarchy must see as one (ADR-0007). The value itself is left
     * out of the message.
     */
    static PgException malformedValue(Class<?> javaType, RuntimeException cause) {
        return new PgException(
                "malformed " + javaType.getSimpleName() + " value from the server: " + cause.getMessage(), cause);
    }

    @Override
    public byte[] encodeText(T value, CodecContext context) {
        return encodeAsText(value, context).getBytes(context.encoding());
    }

    /** Decodes the text-format representation. */
    protected abstract T decodeText(String text, CodecContext context);

    /** The text-format representation of a value; defaults to {@code toString()}. */
    protected String encodeAsText(T value, CodecContext context) {
        return value.toString();
    }

    /** Decodes the binary-format representation; unsupported until a subtype overrides it. */
    protected T decodeBinary(ByteSlice value, CodecContext context) {
        throw new UnsupportedOperationException(
                "binary decoding for " + javaType.getSimpleName() + " is not yet implemented");
    }

    /** Converts a wire slice to a String in the session encoding (fails loudly on invalid bytes). */
    protected static String asText(ByteSlice value, CodecContext context) {
        return context.decode(value.array(), value.offset(), value.length());
    }

    /** Reads a big-endian 16-bit binary value, requiring exactly two bytes. */
    protected static short binaryInt16(ByteSlice value) {
        requireBinaryLength(value, 2);
        return (short) BinaryNumbers.uint16(value, 0);
    }

    /** Reads a big-endian unsigned 16-bit value at {@code index} within the slice (multi-field reads). */
    protected static int binaryUInt16At(ByteSlice value, int index) {
        return BinaryNumbers.uint16(value, index);
    }

    /** Reads a big-endian signed 16-bit value at {@code index} within the slice. */
    protected static short binaryInt16At(ByteSlice value, int index) {
        return (short) BinaryNumbers.uint16(value, index);
    }

    /** Reads a big-endian signed 32-bit value at {@code index} within the slice. */
    protected static int binaryInt32At(ByteSlice value, int index) {
        return BinaryNumbers.int32(value, index);
    }

    /** Reads a big-endian 32-bit binary value, requiring exactly four bytes. */
    protected static int binaryInt32(ByteSlice value) {
        requireBinaryLength(value, 4);
        return BinaryNumbers.int32(value, 0);
    }

    /** Reads a big-endian 64-bit binary value, requiring exactly eight bytes. */
    protected static long binaryInt64(ByteSlice value) {
        requireBinaryLength(value, 8);
        return BinaryNumbers.int64(value, 0);
    }

    /**
     * Writes {@code value} as its base-10 ASCII digits straight into {@code buf}, no intermediate
     * {@code String} or {@code byte[]} (the write-through path for the integer codecs, task 6c). Digits
     * are emitted most-significant first by dividing down from the highest power of ten.
     */
    protected static void writeAsciiDecimal(PgWriteBuffer buf, long value) {
        if (value == Long.MIN_VALUE) {
            // Long.MIN_VALUE cannot be negated; write its fixed digit string.
            for (int i = 0; i < MIN_LONG_DIGITS.length; i++) {
                buf.writeByte(MIN_LONG_DIGITS[i]);
            }
            return;
        }
        if (value < 0) {
            buf.writeByte('-');
            value = -value;
        }
        long divisor = 1;
        while (value / divisor >= 10) {
            divisor *= 10;
        }
        while (divisor > 0) {
            buf.writeByte('0' + (int) ((value / divisor) % 10));
            divisor /= 10;
        }
    }

    private static final byte[] MIN_LONG_DIGITS =
            "-9223372036854775808".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    /** Writes a big-endian 16-bit value (binary int2 parameter, task 10). */
    protected static void writeBinaryInt16(PgWriteBuffer buf, short value) {
        buf.writeShort(value);
    }

    /** Writes a big-endian 32-bit value (binary int4 parameter, task 10). */
    protected static void writeBinaryInt32(PgWriteBuffer buf, int value) {
        buf.writeInt(value);
    }

    /** Writes a big-endian 64-bit value (binary int8 parameter, task 10). */
    protected static void writeBinaryInt64(PgWriteBuffer buf, long value) {
        buf.writeInt((int) (value >>> 32));
        buf.writeInt((int) value);
    }

    /** Rejects a binary value whose length does not match the fixed-width type's size. */
    protected static void requireBinaryLength(ByteSlice value, int expected) {
        if (value.length() != expected) {
            throw new PgException(
                    "expected " + expected + " bytes for a fixed-width binary value, got " + value.length());
        }
    }
}
