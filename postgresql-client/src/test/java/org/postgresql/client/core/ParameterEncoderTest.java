package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.core.internal.ParameterTyping;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.message.BindValues;

/**
 * Verifies that {@link ParameterEncoder} resolves the declared type OID for erased range and
 * multirange parameters from the runtime class of a bound value (N3.1). The assertions exercise
 * the write-through {@code encodeDeferred} path (the only encode path since the eager byte[][]
 * form was removed, cleanup-001 C3), materializing each value from its Bind wire form.
 */
class ParameterEncoderTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    /** The materialized encoding: declared OIDs, per-parameter formats, value bytes (null = SQL NULL). */
    private record Encoded(int[] typeOids, int[] parameterFormatCodes, byte[][] values) {}

    private Encoded encode(Object... parameters) {
        ParameterEncoder.Deferred deferred = encodeDeferred(parameters);
        BindValues values = deferred.values();
        byte[][] materialized = new byte[values.count()][];
        for (int i = 0; i < values.count(); i++) {
            materialized[i] = valueBytes(values, i);
        }
        return new Encoded(deferred.typeOids(), deferred.parameterFormatCodes(), materialized);
    }

    private ParameterEncoder.Deferred encodeDeferred(Object... parameters) {
        return ParameterEncoder.encodeDeferred(Arrays.asList(parameters), registry, context, StringType.VARCHAR);
    }

    /** Writes one value in its Bind wire form and strips the 4-byte length prefix (-1 = NULL). */
    private static byte[] valueBytes(BindValues values, int index) {
        PgWriteBuffer buf = new PgWriteBuffer();
        values.writeValue(index, buf);
        byte[] framed = buf.toByteArray();
        int length = ((framed[0] & 0xFF) << 24)
                | ((framed[1] & 0xFF) << 16)
                | ((framed[2] & 0xFF) << 8)
                | (framed[3] & 0xFF);
        return length < 0 ? null : Arrays.copyOfRange(framed, 4, 4 + length);
    }

    private static String text(byte[] value) {
        return new String(value, StandardCharsets.UTF_8);
    }

    /** Decodes an encoded array parameter's binary value back to its nested-{@link List} form. */
    private List<?> decodeBinaryArray(int arrayOid, byte[] value) {
        return (List<?>) registry.forOid(arrayOid)
                .decode(new ByteSlice(value, 0, value.length), ProtocolConstants.FORMAT_BINARY, context);
    }

    @Test
    void parameterlessEncodeReturnsSharedEmpty() {
        // A parameterless execute (e.g. SELECT 1) must not allocate: every empty encode returns the
        // one shared instance whose arrays are all empty.
        ParameterEncoder.Deferred encoded = encodeDeferred();
        assertSame(encoded, encodeDeferred());
        assertEquals(0, encoded.typeOids().length);
        assertEquals(0, encoded.parameterFormatCodes().length);
        assertEquals(0, encoded.values().count());
    }

    @Test
    void allTextEncodesShareTheEmptyFormatArray() {
        // The "all text" format array is never mutated downstream, so every text-only encode reuses one
        // empty array rather than allocating a fresh int[0].
        ParameterEncoder.Deferred a = encodeDeferred("x");
        ParameterEncoder.Deferred b = encodeDeferred("y");
        assertSame(a.parameterFormatCodes(), b.parameterFormatCodes());
        assertSame(encodeDeferred().parameterFormatCodes(), a.parameterFormatCodes());
    }

    @Test
    void binaryPreferringParameterGetsAPerParameterFormatArray() { // task 10
        // A stable scalar (int4) binds in binary, so the format array is per-parameter, not the shared
        // empty "all text"; a text parameter beside it stays text.
        Encoded encoded = encode(42, "x");
        assertArrayEquals(
                new int[] {ProtocolConstants.FORMAT_BINARY, ProtocolConstants.FORMAT_TEXT},
                encoded.parameterFormatCodes());
        // The int4 value is now its 4 big-endian bytes, not the ASCII "42".
        assertArrayEquals(new byte[] {0, 0, 0, 42}, encoded.values()[0]);
    }

    @Test
    void bindsIntRangeAsInt4range() {
        Encoded encoded = encode(new PgRange<>(1, true, 10, false));
        assertEquals(Oids.INT4RANGE, encoded.typeOids()[0]);
        assertEquals("[1,10)", text(encoded.values()[0]));
    }

    @Test
    void bindsDateRangeAsDaterange() {
        Encoded encoded = encode(new PgRange<>(LocalDate.of(2024, 1, 1), true, LocalDate.of(2024, 2, 1), false));
        assertEquals(Oids.DATERANGE, encoded.typeOids()[0]);
        assertEquals("[2024-01-01,2024-02-01)", text(encoded.values()[0]));
    }

    @Test
    void bindsLongMultirangeAsInt8multirange() {
        PgMultirange<Long> multirange = new PgMultirange<>(List.of(new PgRange<>(1L, true, 5L, false)));
        Encoded encoded = encode(multirange);
        assertEquals(Oids.INT8MULTIRANGE, encoded.typeOids()[0]);
        assertEquals("{[1,5)}", text(encoded.values()[0]));
    }

    @Test
    void resolvesElementTypeFromUpperWhenLowerIsUnbounded() {
        Encoded encoded = encode(new PgRange<>(null, false, 100L, true));
        assertEquals(Oids.INT8RANGE, encoded.typeOids()[0]);
        assertEquals("(,100]", text(encoded.values()[0]));
    }

    @Test
    void undeterminableRangeFallsBackToUnspecifiedOid() {
        // An empty range carries no bound to resolve the element type from.
        Encoded encoded = encode(PgRange.empty());
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertEquals("empty", text(encoded.values()[0]));
    }

    @Test
    void typedNullDeclaresItsOidWithNoValue() {
        Encoded encoded = encode(new TypedNull(Oids.INT4));
        assertEquals(Oids.INT4, encoded.typeOids()[0]);
        assertNull(encoded.values()[0]);
    }

    @Test
    void plainNullIsUntyped() {
        Encoded encoded = encode(new Object[] {null});
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertNull(encoded.values()[0]);
    }

    @Test
    void typedTextDeclaresItsOidAndSendsTheTextAsIs() {
        // 90210 stands in for a per-database extension type OID (e.g. hstore) no codec knows.
        Encoded encoded = encode(new TypedText(90210, "\"a\"=>\"1\""));
        assertEquals(90210, encoded.typeOids()[0]);
        assertEquals("\"a\"=>\"1\"", text(encoded.values()[0]));
    }

    @Test
    void typedTextRejectsNullText() {
        assertThrows(IllegalArgumentException.class, () -> new TypedText(90210, null));
    }

    @Test
    void bindsIntegerListAsInt4Array() {
        Encoded encoded = encode(List.of(1, 2, 3));
        assertEquals(Oids.INT4_ARRAY, encoded.typeOids()[0]);
        // int4[] binds in binary (the allocation-free array path), so its value is the binary wire
        // form; decode it back rather than reading it as a text literal.
        assertEquals(ProtocolConstants.FORMAT_BINARY, encoded.parameterFormatCodes()[0]);
        assertEquals(List.of(1, 2, 3), decodeBinaryArray(Oids.INT4_ARRAY, encoded.values()[0]));
    }

    @Test
    void bindsStringListAsTextArrayNotCharArray() {
        Encoded encoded = encode(List.of("a", "b"));
        assertEquals(Oids.TEXT_ARRAY, encoded.typeOids()[0]);
        assertEquals("{a,b}", text(encoded.values()[0]));
    }

    @Test
    void bindsLongListAsInt8Array() {
        assertEquals(Oids.INT8_ARRAY, encode(List.of(1L, 2L)).typeOids()[0]);
    }

    @Test
    void bindsNestedListAsMultiDimensionalArray() {
        Encoded encoded = encode(List.of(List.of(1, 2), List.of(3, 4)));
        assertEquals(Oids.INT4_ARRAY, encoded.typeOids()[0]);
        assertEquals(List.of(List.of(1, 2), List.of(3, 4)), decodeBinaryArray(Oids.INT4_ARRAY, encoded.values()[0]));
    }

    @Test
    void resolvesElementTypePastLeadingNulls() {
        Encoded encoded = encode(Arrays.asList(null, 5, null));
        assertEquals(Oids.INT4_ARRAY, encoded.typeOids()[0]);
        assertEquals(Arrays.asList(null, 5, null), decodeBinaryArray(Oids.INT4_ARRAY, encoded.values()[0]));
    }

    @Test
    void emptyListFallsBackToUnspecifiedOid() {
        Encoded encoded = encode(List.of());
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertEquals("{}", text(encoded.values()[0]));
    }

    @Test
    void allNullListFallsBackToUnspecifiedOid() {
        Encoded encoded = encode(Arrays.asList((Object) null, null));
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertEquals("{NULL,NULL}", text(encoded.values()[0]));
    }

    @Test
    void listOfUnmappedElementTypeIsRejected() {
        assertThrows(PgException.class, () -> encode(List.of(new Object())));
    }

    @Test
    void textParametersEncodeInTheSessionEncoding() {
        // A String parameter is held as a String and encoded straight into the wire buffer at Bind
        // time rather than into a byte[] at resolve time, so the bytes are produced by a different
        // path than getBytes: pin that the wire form is identical, ASCII and not.
        String cafe = "caf" + (char) 0x00E9;
        Encoded utf8 = encode("plain", cafe);
        assertEquals(Oids.VARCHAR, utf8.typeOids()[0]);
        assertArrayEquals("plain".getBytes(StandardCharsets.UTF_8), utf8.values()[0]);
        assertArrayEquals(cafe.getBytes(StandardCharsets.UTF_8), utf8.values()[1]);

        // The session encoding, not UTF-8, decides the bytes (ADR-0011).
        CodecContext latin1 =
                new CodecContext(StandardCharsets.ISO_8859_1, context.integerDatetimes(), context.sessionZone());
        ParameterEncoder.Deferred deferred =
                ParameterEncoder.encodeDeferred(List.of(cafe), registry, latin1, StringType.VARCHAR);
        assertArrayEquals(cafe.getBytes(StandardCharsets.ISO_8859_1), valueBytes(deferred.values(), 0));
    }

    @Test
    void aNullTextParameterStaysSqlNull() {
        Encoded encoded = encode((Object) null);
        assertNull(encoded.values()[0]);
    }
}
