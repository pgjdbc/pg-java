package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;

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

    /** Converts a wire slice to a String in the session encoding. */
    protected static String asText(ByteSlice value, CodecContext context) {
        return new String(value.array(), value.offset(), value.length(), context.encoding());
    }
}
