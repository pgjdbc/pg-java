package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;

/**
 * A base {@link Codec} for the common text-first case: it converts the wire slice to a String in
 * the session encoding and delegates to {@link #decodeText}, and encodes via {@link #encodeText}.
 * Binary decoding throws until a subtype overrides {@link #decodeBinary} (the simple-query path
 * is text-only; binary support arrives with the extended protocol in Phase 11).
 *
 * @param <T> the natural Java type
 */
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
        return oids.length > 0 ? oids[0] : com.jackdb.pgjava.protocol.Oids.UNSPECIFIED;
    }

    @Override
    public final T decode(ByteSlice value, int formatCode, CodecContext context) {
        if (formatCode == ProtocolConstants.FORMAT_BINARY) {
            return decodeBinary(value, context);
        }
        return decodeText(asText(value, context), context);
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
        return (short) (((value.at(0) & 0xFF) << 8) | (value.at(1) & 0xFF));
    }

    /** Reads a big-endian unsigned 16-bit value at {@code index} within the slice (multi-field reads). */
    protected static int binaryUInt16At(ByteSlice value, int index) {
        return ((value.at(index) & 0xFF) << 8) | (value.at(index + 1) & 0xFF);
    }

    /** Reads a big-endian signed 16-bit value at {@code index} within the slice. */
    protected static short binaryInt16At(ByteSlice value, int index) {
        return (short) binaryUInt16At(value, index);
    }

    /** Reads a big-endian signed 32-bit value at {@code index} within the slice. */
    protected static int binaryInt32At(ByteSlice value, int index) {
        return ((value.at(index) & 0xFF) << 24)
                | ((value.at(index + 1) & 0xFF) << 16)
                | ((value.at(index + 2) & 0xFF) << 8)
                | (value.at(index + 3) & 0xFF);
    }

    /** Reads a big-endian 32-bit binary value, requiring exactly four bytes. */
    protected static int binaryInt32(ByteSlice value) {
        requireBinaryLength(value, 4);
        return ((value.at(0) & 0xFF) << 24)
                | ((value.at(1) & 0xFF) << 16)
                | ((value.at(2) & 0xFF) << 8)
                | (value.at(3) & 0xFF);
    }

    /** Reads a big-endian 64-bit binary value, requiring exactly eight bytes. */
    protected static long binaryInt64(ByteSlice value) {
        requireBinaryLength(value, 8);
        long result = 0;
        for (int i = 0; i < 8; i++) {
            result = (result << 8) | (value.at(i) & 0xFF);
        }
        return result;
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
