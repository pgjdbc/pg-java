package org.postgresql.client.core.codec;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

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
@Experimental
public interface Codec<T> {

    /** The natural Java type this codec produces and accepts. */
    Class<T> javaType();

    /** The PostgreSQL type OIDs this codec handles. */
    int[] oids();

    /**
     * The primary type OID this codec declares -- the first of {@link #oids()}, or
     * {@link Oids#UNSPECIFIED} when it declares none. A non-cloning accessor for the bind path,
     * which needs only the first OID per parameter (N5.7 P10); the default clones via {@link #oids()},
     * but {@link AbstractCodec} overrides it to read its array directly.
     */
    default int primaryOid() {
        int[] declared = oids();
        return declared.length > 0 ? declared[0] : Oids.UNSPECIFIED;
    }

    /**
     * The PostgreSQL type name this codec handles, or {@code null} when it has none to declare.
     * Built-in type names are known statically, so built-in codecs leave this null; a codec
     * registered for a dynamically-resolved type (an extension type such as {@code hstore}, whose
     * OID is assigned per database) can report the name here so result-set metadata reflects it.
     */
    default @Nullable String typeName() {
        return null;
    }

    /** Decodes a non-null wire value in the given format into the Java value. */
    T decode(ByteSlice value, int formatCode, CodecContext context);

    /**
     * Renders a non-null wire value as its PostgreSQL text form for {@code getString}. The default
     * decodes and stringifies (bytes render with the session encoding), which is exact for types
     * whose natural Java value round-trips to text. A codec whose type has wire values with no
     * representation in that Java type overrides this so {@code getString} still succeeds -- notably
     * numeric {@code NaN}/{@code Infinity}, which has no {@link java.math.BigDecimal} form and would
     * otherwise throw (analysis-013 F2).
     */
    default String textValue(ByteSlice value, int formatCode, CodecContext context) {
        Object decoded = decode(value, formatCode, context);
        if (decoded instanceof byte[] bytes) {
            return context.decode(bytes, 0, bytes.length);
        }
        return String.valueOf(decoded);
    }

    /** Encodes a non-null value to its text-format wire bytes (for query parameters, Phase 11). */
    byte[] encodeText(T value, CodecContext context);

    /**
     * Encodes a non-null value's text-format wire bytes straight into {@code buf} (write-through,
     * task 6c). The default delegates to {@link #encodeText}; codecs whose text form is pure ASCII
     * (the integer family, bool) override this to write into the buffer without allocating an
     * intermediate {@code byte[]}, which is the batch/insert win.
     */
    default void encodeTextTo(PgWriteBuffer buf, T value, CodecContext context) {
        buf.writeBytes(encodeText(value, context));
    }

    /**
     * Whether this codec's values should be bound in binary format (task 10). Only stable, fixed-width
     * scalars whose binary send form is unambiguous return true; the parameter's declared type OID is
     * the same as for the text path, so binary changes only the value bytes, never the resolved type.
     * When true, {@link #encodeBinaryTo} must be implemented.
     */
    default boolean prefersBinaryParameter() {
        return false;
    }

    /**
     * Encodes a non-null value's binary-format wire bytes straight into {@code buf}. Only meaningful
     * when {@link #prefersBinaryParameter()} is true; the default throws.
     */
    default void encodeBinaryTo(PgWriteBuffer buf, T value, CodecContext context) {
        throw new UnsupportedOperationException(
                "binary parameter encoding for " + javaType().getSimpleName() + " is not supported");
    }

    /** Encodes a non-null value to a fresh binary-format {@code byte[]} (via {@link #encodeBinaryTo}). */
    default byte[] encodeBinary(T value, CodecContext context) {
        PgWriteBuffer buf = new PgWriteBuffer();
        encodeBinaryTo(buf, value, context);
        return buf.toByteArray();
    }

    /** The wire format the driver prefers for this type when it controls the choice. */
    default int preferredFormat() {
        return ProtocolConstants.FORMAT_TEXT;
    }
}
