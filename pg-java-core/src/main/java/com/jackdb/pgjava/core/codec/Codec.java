package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;

/**
 * Decodes a PostgreSQL wire value into a Java value and encodes a Java value back to the wire
 * (ADR-0011). A codec handles one or more type OIDs and one natural Java type.
 *
 * <p>Decoding receives the raw column bytes and the wire {@code formatCode}
 * ({@link ProtocolConstants#FORMAT_TEXT} or {@link ProtocolConstants#FORMAT_BINARY}); SQL NULL
 * is handled by the caller and never passed here. The simple-query path always delivers text;
 * binary decoding is consulted only once the extended protocol requests it (Phase 11).
 *
 * <p>{@link #preferredFormat()} expresses the conservative binary policy: stable built-in
 * scalars prefer binary, while complex and user-defined types prefer text, because text is more
 * portable across server versions. The result-format policy in Phase 11 (C11.3) consults this.
 *
 * @param <T> the natural Java type for the handled PostgreSQL type
 */
public interface Codec<T> {

    /** The natural Java type this codec produces and accepts. */
    Class<T> javaType();

    /** The PostgreSQL type OIDs this codec handles. */
    int[] oids();

    /** Decodes a non-null wire value in the given format into the Java value. */
    T decode(ByteSlice value, int formatCode, CodecContext context);

    /** Encodes a non-null value to its text-format wire bytes (for query parameters, Phase 11). */
    byte[] encodeText(T value, CodecContext context);

    /** The wire format the driver prefers for this type when it controls the choice. */
    default int preferredFormat() {
        return ProtocolConstants.FORMAT_TEXT;
    }
}
