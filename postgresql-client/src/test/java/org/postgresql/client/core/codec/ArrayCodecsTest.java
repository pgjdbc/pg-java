package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

class ArrayCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    @SuppressWarnings("unchecked")
    private List<Object> decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return (List<Object>) registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    @SuppressWarnings("unchecked")
    private List<Object> decodeBinary(int oid, byte[] bytes) {
        return (List<Object>) registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_BINARY, context);
    }

    /** A 1-D binary int4 array; a {@code null} element is encoded as a -1 length. */
    private static byte[] int4ArrayBinary(Integer... elems) {
        boolean hasNull = false;
        for (Integer e : elems) {
            hasNull |= e == null;
        }
        ByteBuffer buf = ByteBuffer.allocate(20 + elems.length * 8);
        buf.putInt(1)
                .putInt(hasNull ? 1 : 0)
                .putInt(Oids.INT4)
                .putInt(elems.length)
                .putInt(1);
        for (Integer e : elems) {
            if (e == null) {
                buf.putInt(-1);
            } else {
                buf.putInt(4).putInt(e);
            }
        }
        return Arrays.copyOf(buf.array(), buf.position());
    }

    @Test
    void decodesIntArray() {
        assertEquals(List.of(1, 2, 3), decode(Oids.INT4_ARRAY, "{1,2,3}"));
    }

    @Test
    void binaryArrayDimensionCountIsCapped() { // N1.21: bound allocations before trusting the header
        // 7 dimensions exceeds PostgreSQL's MAXDIM of 6; only corrupt data can claim it.
        ByteBuffer buf = ByteBuffer.allocate(12);
        buf.putInt(7).putInt(0).putInt(Oids.INT4);
        PgException e = assertThrows(PgException.class, () -> decodeBinary(Oids.INT4_ARRAY, buf.array()));
        assertTrue(e.getMessage().contains("dimension count"), e.getMessage());
    }

    @Test
    void binaryArrayDimsProductMustFitTheRemainingBytes() { // N1.21: OOM guard
        // One dimension claiming Integer.MAX_VALUE elements with no element bytes at all.
        ByteBuffer buf = ByteBuffer.allocate(20);
        buf.putInt(1).putInt(0).putInt(Oids.INT4).putInt(Integer.MAX_VALUE).putInt(1);
        PgException e = assertThrows(PgException.class, () -> decodeBinary(Oids.INT4_ARRAY, buf.array()));
        assertTrue(e.getMessage().contains("bytes remain"), e.getMessage());
    }

    @Test
    void binaryArrayDimsProductOverflowFailsLoudly() { // N1.21
        // 65536 x 65536 elements overflows an int before any element is read.
        ByteBuffer buf = ByteBuffer.allocate(28);
        buf.putInt(2)
                .putInt(0)
                .putInt(Oids.INT4)
                .putInt(65536)
                .putInt(1)
                .putInt(65536)
                .putInt(1);
        PgException e = assertThrows(PgException.class, () -> decodeBinary(Oids.INT4_ARRAY, buf.array()));
        assertTrue(e.getMessage().contains("overflows"), e.getMessage());
    }

    @Test
    void binaryArrayElementLengthCannotEscapeTheValueSlice() { // N1.21
        // One element claiming 100 bytes when only 4 remain: an unchecked length would slice
        // into the neighboring bytes of the shared frame buffer.
        ByteBuffer buf = ByteBuffer.allocate(28);
        buf.putInt(1)
                .putInt(0)
                .putInt(Oids.INT4)
                .putInt(1)
                .putInt(1)
                .putInt(100)
                .putInt(42);
        PgException e = assertThrows(PgException.class, () -> decodeBinary(Oids.INT4_ARRAY, buf.array()));
        assertTrue(e.getMessage().contains("exceeds the remaining"), e.getMessage());
    }

    @Test
    void decodesEmptyArray() {
        assertEquals(List.of(), decode(Oids.INT4_ARRAY, "{}"));
    }

    @Test
    void decodesQuotedElementsAndNulls() {
        List<Object> values = decode(Oids.TEXT_ARRAY, "{a,\"b,c\",\"quote\\\"d\",NULL}");
        assertEquals("a", values.get(0));
        assertEquals("b,c", values.get(1));
        assertEquals("quote\"d", values.get(2));
        assertNull(values.get(3));
    }

    @Test
    void quotedNullIsTheStringNull() {
        assertEquals(List.of("NULL"), decode(Oids.TEXT_ARRAY, "{\"NULL\"}"));
    }

    @Test
    void decodesMultiDimensionalArray() {
        assertEquals(List.of(List.of(1, 2), List.of(3, 4)), decode(Oids.INT4_ARRAY, "{{1,2},{3,4}}"));
    }

    @Test
    void textArrayAtTheDimensionLimitDecodes() {
        List<Object> value = decode(Oids.INT4_ARRAY, "{{{{{{1}}}}}}");
        assertEquals(List.of(List.of(List.of(List.of(List.of(List.of(1)))))), value);
    }

    @Test
    void textArrayNestingIsCapped() {
        // The parser recurses once per '{'; a server-supplied value nested thousands deep used to
        // overflow the stack with an Error rather than fail as a PgException.
        String deep = "{".repeat(20_000) + "}".repeat(20_000);
        PgException e = assertThrows(PgException.class, () -> decode(Oids.INT4_ARRAY, deep));
        assertTrue(e.getMessage().contains("dimension"), e.getMessage());
        assertThrows(PgException.class, () -> decode(Oids.INT4_ARRAY, "{{{{{{{1}}}}}}}"));
    }

    @Test
    void skipsDimensionPrefix() {
        assertEquals(List.of(7, 8, 9), decode(Oids.INT4_ARRAY, "[-1:1]={7,8,9}"));
    }

    @Test
    void decodesIntArrayBinary() {
        assertEquals(List.of(1, 2, 3), decodeBinary(Oids.INT4_ARRAY, int4ArrayBinary(1, 2, 3)));
    }

    @Test
    void decodesArrayWithNullBinary() {
        List<Object> values = decodeBinary(Oids.INT4_ARRAY, int4ArrayBinary(1, null, 3));
        assertEquals(1, values.get(0));
        assertNull(values.get(1));
        assertEquals(3, values.get(2));
    }

    @Test
    void decodesEmptyArrayBinary() {
        ByteBuffer buf = ByteBuffer.allocate(12);
        buf.putInt(0).putInt(0).putInt(Oids.INT4); // ndim=0
        assertEquals(List.of(), decodeBinary(Oids.INT4_ARRAY, buf.array()));
    }

    @Test
    void decodesMultiDimensionalArrayBinary() {
        ByteBuffer buf = ByteBuffer.allocate(12 + 16 + 4 * 8);
        buf.putInt(2).putInt(0).putInt(Oids.INT4); // ndim=2, hasnull, elemtype
        buf.putInt(2).putInt(1); // dim0 length=2, lower bound
        buf.putInt(2).putInt(1); // dim1 length=2, lower bound
        for (int v : new int[] {1, 2, 3, 4}) {
            buf.putInt(4).putInt(v);
        }
        assertEquals(
                List.of(List.of(1, 2), List.of(3, 4)),
                decodeBinary(Oids.INT4_ARRAY, Arrays.copyOf(buf.array(), buf.position())));
    }

    @Test
    void decodesNumericArrayBinaryViaElementCodec() {
        // Variable-length element: the numeric binary decoder runs on each element sub-slice.
        ByteBuffer buf = ByteBuffer.allocate(12 + 8 + 4 + 12);
        buf.putInt(1).putInt(0).putInt(Oids.NUMERIC).putInt(1).putInt(1); // header + one dimension
        buf.putInt(12); // element byte length
        // binary numeric 1.5: ndigits=2, weight=0, sign=0, dscale=1, digits [1, 5000]
        buf.putShort((short) 2).putShort((short) 0).putShort((short) 0).putShort((short) 1);
        buf.putShort((short) 1).putShort((short) 5000);
        assertEquals(
                List.of(new BigDecimal("1.5")),
                decodeBinary(Oids.NUMERIC_ARRAY, Arrays.copyOf(buf.array(), buf.position())));
    }

    @Test
    void binaryArrayMatchesTextDecode() {
        assertEquals(decode(Oids.INT4_ARRAY, "{1,2,3}"), decodeBinary(Oids.INT4_ARRAY, int4ArrayBinary(1, 2, 3)));
    }

    @Test
    void arrayFormatPreferenceFollowsElement() {
        // An array prefers binary iff its element type does.
        assertEquals(
                ProtocolConstants.FORMAT_BINARY,
                registry.forOid(Oids.INT4_ARRAY).preferredFormat());
        assertEquals(
                ProtocolConstants.FORMAT_BINARY,
                registry.forOid(Oids.NUMERIC_ARRAY).preferredFormat());
        assertEquals(
                ProtocolConstants.FORMAT_TEXT, registry.forOid(Oids.TEXT_ARRAY).preferredFormat());
        assertEquals(
                ProtocolConstants.FORMAT_TEXT, registry.forOid(Oids.JSONB_ARRAY).preferredFormat());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void encodesArrayLiteral() {
        Codec codec = registry.forOid(Oids.TEXT_ARRAY);
        byte[] encoded = codec.encodeText(List.of("a", "b,c"), context);
        assertEquals("{a,\"b,c\"}", new String(encoded, StandardCharsets.UTF_8));
    }

    /** The write-through {@code encodeTextTo} (N5.7) must produce byte-for-byte the {@code encodeText} literal. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void assertWriteThroughMatchesRender(int arrayOid, List<?> value) {
        Codec codec = registry.forOid(arrayOid);
        byte[] viaRender = codec.encodeText(value, context);
        org.postgresql.client.protocol.buffer.PgWriteBuffer buf =
                new org.postgresql.client.protocol.buffer.PgWriteBuffer();
        codec.encodeTextTo(buf, value, context);
        assertArrayEquals(viaRender, buf.toByteArray(), "encodeTextTo vs render for " + value);
    }

    @Test
    void writeThroughEncodeMatchesRenderForEveryElementShape() {
        // Unquoted fast path (numeric/bool/uuid element) and the quoting fallback (text) must both
        // match the String-building render exactly, including nested arrays and NULLs.
        assertWriteThroughMatchesRender(Oids.INT4_ARRAY, List.of(1, 22, 333, -4));
        assertWriteThroughMatchesRender(Oids.INT8_ARRAY, List.of(1L, 9_000_000_000L));
        assertWriteThroughMatchesRender(Oids.NUMERIC_ARRAY, List.of(new BigDecimal("1.5"), new BigDecimal("-2.25")));
        assertWriteThroughMatchesRender(Oids.BOOL_ARRAY, List.of(true, false));
        assertWriteThroughMatchesRender(
                Oids.TEXT_ARRAY, Arrays.asList("a", "b,c", "quote\"d", "back\\slash", " spaced ", "", "NULL", null));
        assertWriteThroughMatchesRender(Oids.TEXT_ARRAY, List.of(List.of("x", "y,z"), List.of("w"))); // nested text[][]
        assertWriteThroughMatchesRender(Oids.INT4_ARRAY, List.of(List.of(1, 2), List.of(3, 4))); // nested int[][]
    }

    @Test
    void byteParserRoundTripsThroughRenderForEveryElementShape() {
        // The byte-level parser (N5.7) must decode exactly what render produces, for the tricky
        // shapes: embedded specials, whitespace, nulls, nested, and the numeric fast path.
        assertRoundTrip(Oids.INT4_ARRAY, List.of(1, 22, 333));
        assertRoundTrip(Oids.NUMERIC_ARRAY, List.of(new BigDecimal("1.5"), new BigDecimal("-2.25")));
        assertRoundTrip(Oids.TEXT_ARRAY, Arrays.asList("a", "b,c", "quote\"d", "back\\slash", " spaced ", "", null));
        assertRoundTrip(Oids.TEXT_ARRAY, List.of(List.of("x", "y,z"), List.of("w")));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void assertRoundTrip(int arrayOid, List<?> value) {
        Codec codec = registry.forOid(arrayOid);
        byte[] literal = codec.encodeText(value, context);
        Object decoded =
                codec.decode(new ByteSlice(literal, 0, literal.length), ProtocolConstants.FORMAT_TEXT, context);
        assertEquals(value, decoded, "round trip for " + value);
    }

    @Test
    void byteParserHandlesLeadingWhitespaceAndDimensionPrefix() {
        assertEquals(List.of(7, 8, 9), decode(Oids.INT4_ARRAY, "[2:4]={7,8,9}"));
        assertEquals(List.of(1, 2), decode(Oids.INT4_ARRAY, "  { 1 , 2 } "));
    }

    @SuppressWarnings("unchecked")
    private byte[] encodeBinary(int oid, List<?> value) {
        return ((Codec<Object>) registry.forOid(oid)).encodeBinary(value, context);
    }

    @Test
    void arrayParameterFormatFollowsElement() {
        // An array binds in binary iff its element type does; this is what routes the batch
        // array-rewrite onto the allocation-free binary encoder instead of the text literal.
        assertTrue(registry.forOid(Oids.INT4_ARRAY).prefersBinaryParameter());
        assertTrue(registry.forOid(Oids.INT8_ARRAY).prefersBinaryParameter());
        assertFalse(registry.forOid(Oids.TEXT_ARRAY).prefersBinaryParameter());
        assertFalse(registry.forOid(Oids.JSONB_ARRAY).prefersBinaryParameter());
    }

    @Test
    void encodesBinaryIntArray() {
        // Encodes to the exact binary wire form, and round-trips through the decoder.
        assertArrayEquals(int4ArrayBinary(1, 2, 3), encodeBinary(Oids.INT4_ARRAY, List.of(1, 2, 3)));
        assertEquals(List.of(1, 2, 3), decodeBinary(Oids.INT4_ARRAY, encodeBinary(Oids.INT4_ARRAY, List.of(1, 2, 3))));
    }

    @Test
    void encodesBinaryIntArrayWithNulls() {
        List<Integer> value = Arrays.asList(1, null, 3);
        assertArrayEquals(int4ArrayBinary(1, null, 3), encodeBinary(Oids.INT4_ARRAY, value));
        assertEquals(value, decodeBinary(Oids.INT4_ARRAY, encodeBinary(Oids.INT4_ARRAY, value)));
    }

    @Test
    void encodesEmptyBinaryArrayAsZeroDimension() {
        // PostgreSQL stores every empty array as a zero-dimension array (ndim=0, hasnull=0, elemtype).
        byte[] expected =
                ByteBuffer.allocate(12).putInt(0).putInt(0).putInt(Oids.INT4).array();
        assertArrayEquals(expected, encodeBinary(Oids.INT4_ARRAY, List.of()));
        assertEquals(List.of(), decodeBinary(Oids.INT4_ARRAY, encodeBinary(Oids.INT4_ARRAY, List.of())));
    }

    @Test
    void encodesMultiDimensionalBinaryArray() {
        List<List<Integer>> value = List.of(List.of(1, 2, 3), List.of(4, 5, 6));
        assertEquals(value, decodeBinary(Oids.INT4_ARRAY, encodeBinary(Oids.INT4_ARRAY, value)));
    }

    @Test
    void rejectsRaggedBinaryArray() {
        List<List<Integer>> ragged = List.of(List.of(1, 2), List.of(3));
        assertThrows(PgException.class, () -> encodeBinary(Oids.INT4_ARRAY, ragged));
    }
}
