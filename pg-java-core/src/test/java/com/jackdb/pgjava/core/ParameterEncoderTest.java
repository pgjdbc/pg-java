package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.core.codec.CodecRegistry;
import com.jackdb.pgjava.core.codec.Codecs;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import com.jackdb.pgjava.protocol.message.BindValues;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Verifies that {@link ParameterEncoder} resolves the declared type OID for erased range and
 * multirange parameters from the runtime class of a bound value (N3.1).
 */
class ParameterEncoderTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private ParameterEncoder.Encoded encode(Object... parameters) {
        return ParameterEncoder.encode(Arrays.asList(parameters), registry, context, StringType.VARCHAR);
    }

    private static String text(byte[] value) {
        return new String(value, StandardCharsets.UTF_8);
    }

    @Test
    void parameterlessEncodeReturnsSharedEmpty() {
        // A parameterless execute (e.g. SELECT 1) must not allocate: it returns the shared instance
        // whose arrays are all empty.
        ParameterEncoder.Encoded encoded = encode();
        assertSame(ParameterEncoder.EMPTY, encoded);
        assertEquals(0, encoded.typeOids().length);
        assertEquals(0, encoded.parameterFormatCodes().length);
        assertEquals(0, encoded.values().length);
    }

    @Test
    void allTextEncodesShareTheEmptyFormatArray() {
        // The "all text" format array is never mutated downstream, so every text-only encode reuses one
        // empty array rather than allocating a fresh int[0].
        ParameterEncoder.Encoded a = encode("x");
        ParameterEncoder.Encoded b = encode("y");
        assertSame(a.parameterFormatCodes(), b.parameterFormatCodes());
        assertSame(ParameterEncoder.EMPTY.parameterFormatCodes(), a.parameterFormatCodes());
    }

    @Test
    void binaryPreferringParameterGetsAPerParameterFormatArray() { // task 10
        // A stable scalar (int4) binds in binary, so the format array is per-parameter, not the shared
        // empty "all text"; a text parameter beside it stays text.
        ParameterEncoder.Encoded encoded = encode(42, "x");
        assertArrayEquals(
                new int[] {ProtocolConstants.FORMAT_BINARY, ProtocolConstants.FORMAT_TEXT},
                encoded.parameterFormatCodes());
        // The int4 value is now its 4 big-endian bytes, not the ASCII "42".
        assertArrayEquals(new byte[] {0, 0, 0, 42}, encoded.values()[0]);
    }

    @Test
    void bindsIntRangeAsInt4range() {
        ParameterEncoder.Encoded encoded = encode(new PgRange<>(1, true, 10, false));
        assertEquals(Oids.INT4RANGE, encoded.typeOids()[0]);
        assertEquals("[1,10)", text(encoded.values()[0]));
    }

    @Test
    void bindsDateRangeAsDaterange() {
        ParameterEncoder.Encoded encoded =
                encode(new PgRange<>(LocalDate.of(2024, 1, 1), true, LocalDate.of(2024, 2, 1), false));
        assertEquals(Oids.DATERANGE, encoded.typeOids()[0]);
        assertEquals("[2024-01-01,2024-02-01)", text(encoded.values()[0]));
    }

    @Test
    void bindsLongMultirangeAsInt8multirange() {
        PgMultirange<Long> multirange = new PgMultirange<>(List.of(new PgRange<>(1L, true, 5L, false)));
        ParameterEncoder.Encoded encoded = encode(multirange);
        assertEquals(Oids.INT8MULTIRANGE, encoded.typeOids()[0]);
        assertEquals("{[1,5)}", text(encoded.values()[0]));
    }

    @Test
    void resolvesElementTypeFromUpperWhenLowerIsUnbounded() {
        ParameterEncoder.Encoded encoded = encode(new PgRange<>(null, false, 100L, true));
        assertEquals(Oids.INT8RANGE, encoded.typeOids()[0]);
        assertEquals("(,100]", text(encoded.values()[0]));
    }

    @Test
    void undeterminableRangeFallsBackToUnspecifiedOid() {
        // An empty range carries no bound to resolve the element type from.
        ParameterEncoder.Encoded encoded = encode(PgRange.empty());
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertEquals("empty", text(encoded.values()[0]));
    }

    @Test
    void typedNullDeclaresItsOidWithNoValue() {
        ParameterEncoder.Encoded encoded = encode(new TypedNull(Oids.INT4));
        assertEquals(Oids.INT4, encoded.typeOids()[0]);
        assertNull(encoded.values()[0]);
    }

    @Test
    void plainNullIsUntyped() {
        ParameterEncoder.Encoded encoded = encode(new Object[] {null});
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertNull(encoded.values()[0]);
    }

    @Test
    void bindsIntegerListAsInt4Array() {
        ParameterEncoder.Encoded encoded = encode(List.of(1, 2, 3));
        assertEquals(Oids.INT4_ARRAY, encoded.typeOids()[0]);
        assertEquals("{1,2,3}", text(encoded.values()[0]));
    }

    @Test
    void bindsStringListAsTextArrayNotCharArray() {
        ParameterEncoder.Encoded encoded = encode(List.of("a", "b"));
        assertEquals(Oids.TEXT_ARRAY, encoded.typeOids()[0]);
        assertEquals("{a,b}", text(encoded.values()[0]));
    }

    @Test
    void bindsLongListAsInt8Array() {
        assertEquals(Oids.INT8_ARRAY, encode(List.of(1L, 2L)).typeOids()[0]);
    }

    @Test
    void bindsNestedListAsMultiDimensionalArray() {
        ParameterEncoder.Encoded encoded = encode(List.of(List.of(1, 2), List.of(3, 4)));
        assertEquals(Oids.INT4_ARRAY, encoded.typeOids()[0]);
        assertEquals("{{1,2},{3,4}}", text(encoded.values()[0]));
    }

    @Test
    void resolvesElementTypePastLeadingNulls() {
        ParameterEncoder.Encoded encoded = encode(Arrays.asList(null, 5, null));
        assertEquals(Oids.INT4_ARRAY, encoded.typeOids()[0]);
        assertEquals("{NULL,5,NULL}", text(encoded.values()[0]));
    }

    @Test
    void emptyListFallsBackToUnspecifiedOid() {
        ParameterEncoder.Encoded encoded = encode(List.of());
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertEquals("{}", text(encoded.values()[0]));
    }

    @Test
    void allNullListFallsBackToUnspecifiedOid() {
        ParameterEncoder.Encoded encoded = encode(Arrays.asList((Object) null, null));
        assertEquals(ParameterTyping.UNTYPED_NULL_OID, encoded.typeOids()[0]);
        assertEquals("{NULL,NULL}", text(encoded.values()[0]));
    }

    @Test
    void listOfUnmappedElementTypeIsRejected() {
        assertThrows(PgException.class, () -> encode(List.of(new Object())));
    }

    /** Writes every value of a {@link BindValues} into a buffer in the Bind wire form. */
    private static byte[] writeAll(BindValues values) {
        PgWriteBuffer buf = new PgWriteBuffer();
        for (int i = 0; i < values.count(); i++) {
            values.writeValue(i, buf);
        }
        return buf.toByteArray();
    }

    @Test
    void deferredWriteThroughMatchesEagerAcrossParameterKinds() { // task 6c
        // The write-through (single-execute) path must produce exactly the same declared OIDs and the
        // same length-prefixed value bytes as the eager byte[][] (batch) path across every kind: scalar
        // codecs (int/long/short/bool/double/numeric/bytea), String, SQL NULL, a typed NULL, an array,
        // and a range.
        Object[] parameters = {
            42,
            9_000_000_000L,
            (short) -7,
            Boolean.TRUE,
            3.5d,
            new BigDecimal("12.340"),
            new byte[] {(byte) 0xDE, (byte) 0xAD},
            "hello",
            null,
            new TypedNull(Oids.INT4),
            List.of(1, 2, 3),
            new PgRange<>(1, true, 10, false),
        };
        List<Object> params = Arrays.asList(parameters);
        ParameterEncoder.Encoded eager = ParameterEncoder.encode(params, registry, context, StringType.VARCHAR);
        ParameterEncoder.Deferred deferred =
                ParameterEncoder.encodeDeferred(params, registry, context, StringType.VARCHAR);

        assertArrayEquals(eager.typeOids(), deferred.typeOids(), "declared type OIDs");
        assertArrayEquals(
                writeAll(BindValues.ofByteArrays(eager.values())),
                writeAll(deferred.values()),
                "length-prefixed value bytes");
    }
}
