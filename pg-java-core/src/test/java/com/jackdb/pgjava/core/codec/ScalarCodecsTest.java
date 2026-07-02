package com.jackdb.pgjava.core.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgInterval;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ScalarCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    @SuppressWarnings("unchecked")
    private String encode(Object value) {
        Codec<Object> codec = (Codec<Object>) registry.forType(value.getClass());
        return new String(codec.encodeText(value, context), StandardCharsets.UTF_8);
    }

    private Object decodeBinary(int oid, byte[] bytes) {
        return registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_BINARY, context);
    }

    @Test
    void decodesIntegerFamily() {
        assertEquals((short) 7, decode(Oids.INT2, "7"));
        assertEquals(42, decode(Oids.INT4, "42"));
        assertEquals(9001L, decode(Oids.INT8, "9001"));
    }

    @Test
    void decodesOidTextAndBinary() {
        // analysis-004 F9: binary oid is 4 bytes unsigned, not int8's 8.
        assertEquals(42L, decode(Oids.OID, "42"));
        assertEquals(42L, decodeBinary(Oids.OID, new byte[] {0, 0, 0, 0x2A}));
        // Above Integer.MAX_VALUE: must decode positive, not wrap negative.
        assertEquals(
                4294967294L, decodeBinary(Oids.OID, new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFE}));
        assertEquals(4294967294L, decode(Oids.OID, "4294967294"));
    }

    @Test
    void rejectsEightByteBinaryOid() {
        assertThrows(PgException.class, () -> decodeBinary(Oids.OID, new byte[8]));
    }

    @Test
    void decodesBoolean() {
        assertEquals(Boolean.TRUE, decode(Oids.BOOL, "t"));
        assertEquals(Boolean.FALSE, decode(Oids.BOOL, "f"));
    }

    @Test
    void decodesFloatingPointAndNonFinite() {
        assertEquals(1.5d, decode(Oids.FLOAT8, "1.5"));
        assertEquals(Double.NaN, decode(Oids.FLOAT8, "NaN"));
        assertEquals(Float.POSITIVE_INFINITY, decode(Oids.FLOAT4, "Infinity"));
    }

    @Test
    void decodesNumeric() {
        assertEquals(new BigDecimal("3.14159"), decode(Oids.NUMERIC, "3.14159"));
    }

    @Test
    void decodesByteaHex() {
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, (byte[])
                decode(Oids.BYTEA, "\\xdeadbeef"));
    }

    @Test
    void unknownOidFallsBackToText() {
        assertEquals("hello", decode(9999, "hello"));
    }

    @Test
    void decodesTemporal() {
        assertEquals(LocalDate.of(2024, 1, 15), decode(Oids.DATE, "2024-01-15"));
        assertEquals(LocalDateTime.of(2024, 1, 15, 12, 34, 56), decode(Oids.TIMESTAMP, "2024-01-15 12:34:56"));
        assertEquals(
                OffsetDateTime.parse("2024-01-15T12:34:56+02:00"), decode(Oids.TIMESTAMPTZ, "2024-01-15 12:34:56+02"));
        assertEquals(LocalDate.MAX, decode(Oids.DATE, "infinity"));
    }

    @Test
    void decodesTimestamptzInfinity() { // analysis-004 F14(a)
        assertEquals(OffsetDateTime.MAX, decode(Oids.TIMESTAMPTZ, "infinity"));
        assertEquals(OffsetDateTime.MIN, decode(Oids.TIMESTAMPTZ, "-infinity"));
    }

    @Test
    void decodesBcAndWideYears() { // analysis-004 F14(b)
        assertEquals(LocalDate.of(-2019, 1, 1), decode(Oids.DATE, "2020-01-01 BC"));
        assertEquals(LocalDate.of(10000, 1, 1), decode(Oids.DATE, "10000-01-01"));
        // The ' BC' must not be corrupted into 'TBC'.
        assertEquals(LocalDateTime.of(-43, 3, 15, 12, 0, 0), decode(Oids.TIMESTAMP, "0044-03-15 12:00:00 BC"));
        assertEquals(LocalDateTime.of(10000, 1, 1, 0, 0, 0), decode(Oids.TIMESTAMP, "10000-01-01 00:00:00"));
        assertEquals(
                OffsetDateTime.of(LocalDateTime.of(-43, 3, 15, 12, 0, 0), ZoneOffset.ofHours(2)),
                decode(Oids.TIMESTAMPTZ, "0044-03-15 12:00:00+02 BC"));
    }

    @Test
    void temporalInfinityRoundTripsThroughEncode() { // analysis-004 F14(c)
        assertEquals("infinity", encode(LocalDate.MAX));
        assertEquals("-infinity", encode(LocalDate.MIN));
        assertEquals("infinity", encode(LocalDateTime.MAX));
        assertEquals("infinity", encode(OffsetDateTime.MAX));
        assertEquals("-infinity", encode(OffsetDateTime.MIN));
        assertEquals(LocalDate.MAX, decode(Oids.DATE, encode(LocalDate.MAX)));
        assertEquals(OffsetDateTime.MAX, decode(Oids.TIMESTAMPTZ, encode(OffsetDateTime.MAX)));
    }

    @Test
    void decodesInterval() {
        PgInterval interval = (PgInterval) decode(Oids.INTERVAL, "P1Y2M3DT4H5M6S");
        assertEquals(new PgInterval(1, 2, 3, 4, 5, 6, 0), interval);
    }

    @Test
    void encodesIntervalAsIso8601() {
        assertEquals("P1Y2M3DT4H5M6S", encode(new PgInterval(1, 2, 3, 4, 5, 6, 0)));
        assertEquals("P0Y0M0DT0H0M0S", encode(PgInterval.ZERO));
        assertEquals("P0Y0M0DT0H0M1.5S", encode(new PgInterval(0, 0, 0, 0, 0, 1, 500_000)));
        assertEquals("P0Y0M0DT0H0M0.5S", encode(new PgInterval(0, 0, 0, 0, 0, 0, 500_000)));
        assertEquals("P0Y0M0DT0H0M-1.5S", encode(new PgInterval(0, 0, 0, 0, 0, -1, -500_000)));
    }

    @Test
    void intervalEncodeRoundTripsThroughDecode() {
        PgInterval original = new PgInterval(2, 11, 15, 4, 5, 6, 123_456);
        assertEquals(original, decode(Oids.INTERVAL, encode(original)));
    }

    @Test
    void decodesBinaryIntegerFamily() {
        assertEquals((short) 42, decodeBinary(Oids.INT2, new byte[] {0x00, 0x2A}));
        assertEquals((short) -1, decodeBinary(Oids.INT2, new byte[] {(byte) 0xFF, (byte) 0xFF}));
        assertEquals(42, decodeBinary(Oids.INT4, new byte[] {0, 0, 0, 0x2A}));
        assertEquals(-1, decodeBinary(Oids.INT4, new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}));
        assertEquals(9001L, decodeBinary(Oids.INT8, new byte[] {0, 0, 0, 0, 0, 0, 0x23, 0x29}));
    }

    @Test
    void decodesBinaryFloatingPoint() {
        assertEquals(1.5f, decodeBinary(Oids.FLOAT4, intBytes(Float.floatToIntBits(1.5f))));
        assertEquals(1.5d, decodeBinary(Oids.FLOAT8, longBytes(Double.doubleToLongBits(1.5d))));
        assertEquals(Float.NaN, decodeBinary(Oids.FLOAT4, intBytes(Float.floatToIntBits(Float.NaN))));
    }

    @Test
    void decodesBinaryBoolAndBytea() {
        assertEquals(Boolean.TRUE, decodeBinary(Oids.BOOL, new byte[] {1}));
        assertEquals(Boolean.FALSE, decodeBinary(Oids.BOOL, new byte[] {0}));
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD}, (byte[])
                decodeBinary(Oids.BYTEA, new byte[] {(byte) 0xDE, (byte) 0xAD}));
    }

    @Test
    void rejectsWrongLengthBinaryFixedWidthValue() {
        assertThrows(PgException.class, () -> decodeBinary(Oids.INT4, new byte[] {0, 1}));
    }

    private static byte[] intBytes(int v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private static byte[] longBytes(long v) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) v;
            v >>>= 8;
        }
        return out;
    }

    @Test
    void decodesUuidAndJson() {
        UUID uuid = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        assertEquals(uuid, decode(Oids.UUID, uuid.toString()));
        assertEquals("{\"a\": 1}", decode(Oids.JSONB, "{\"a\": 1}"));
        assertEquals("10.0.0.1/32", decode(Oids.INET, "10.0.0.1/32"));
    }
}
