package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgInterval;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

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

    private String textValueBinary(int oid, byte[] bytes) {
        return registry.forOid(oid)
                .textValue(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_BINARY, context);
    }

    private static byte[] int4(int value) {
        return java.nio.ByteBuffer.allocate(4).putInt(value).array();
    }

    private static byte[] int8(long value) {
        return java.nio.ByteBuffer.allocate(8).putLong(value).array();
    }

    /** The binary date wire form: int4 days since 2000-01-01. */
    private static byte[] dateBinary(LocalDate value) {
        return int4((int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.of(2000, 1, 1), value));
    }

    /** The binary timestamp wire form: int8 microseconds since 2000-01-01 00:00:00. */
    private static byte[] timestampBinary(LocalDateTime value) {
        return int8(java.time.temporal.ChronoUnit.MICROS.between(LocalDateTime.of(2000, 1, 1, 0, 0), value));
    }

    @SuppressWarnings("unchecked")
    private byte[] encodeTextTo(Codec<?> codec, Object value) {
        PgWriteBuffer buf = new PgWriteBuffer();
        ((Codec<Object>) codec).encodeTextTo(buf, value, context);
        return buf.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private void assertWriteThroughMatchesEncodeText(Codec<?> codec, Object value, String expected) {
        // Task 6c: the write-through path must produce exactly the encodeText bytes.
        byte[] viaEncodeText = ((Codec<Object>) codec).encodeText(value, context);
        byte[] viaWriteThrough = encodeTextTo(codec, value);
        assertArrayEquals(expected.getBytes(StandardCharsets.US_ASCII), viaEncodeText, "encodeText " + value);
        assertArrayEquals(viaEncodeText, viaWriteThrough, "encodeTextTo " + value);
    }

    @Test
    void integerAndBoolWriteThroughMatchesEncodeText() { // task 6c
        Codec<?> int2 = registry.forType(Short.class);
        for (short v : new short[] {0, 7, -1, Short.MIN_VALUE, Short.MAX_VALUE}) {
            assertWriteThroughMatchesEncodeText(int2, v, Short.toString(v));
        }
        Codec<?> int4 = registry.forType(Integer.class);
        for (int v : new int[] {0, 42, -42, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertWriteThroughMatchesEncodeText(int4, v, Integer.toString(v));
        }
        Codec<?> int8 = registry.forType(Long.class);
        for (long v : new long[] {0L, 9001L, -9001L, Long.MIN_VALUE, Long.MAX_VALUE}) {
            assertWriteThroughMatchesEncodeText(int8, v, Long.toString(v));
        }
        // oid is decoded to Long but resolved by OID, and covers the full unsigned 32-bit range.
        Codec<?> oid = registry.forOid(Oids.OID);
        for (long v : new long[] {0L, 1L, 4_294_967_295L}) {
            assertWriteThroughMatchesEncodeText(oid, v, Long.toString(v));
        }
        Codec<?> bool = registry.forType(Boolean.class);
        assertWriteThroughMatchesEncodeText(bool, Boolean.TRUE, "t");
        assertWriteThroughMatchesEncodeText(bool, Boolean.FALSE, "f");
    }

    @SuppressWarnings("unchecked")
    private void assertBinaryRoundTrip(int oid, Object value) {
        // Task 10: encode a value in binary and decode it back through the codec's own binary decoder;
        // a faithful round-trip proves encodeBinaryTo writes the exact PostgreSQL binary send form.
        Codec<Object> codec = (Codec<Object>) registry.forOid(oid);
        assertTrue(codec.prefersBinaryParameter(), oid + " should prefer a binary parameter");
        byte[] bytes = codec.encodeBinary(value, context);
        assertEquals(value, decodeBinary(oid, bytes), "binary round trip for " + value);
    }

    @Test
    void binaryParameterEncodingRoundTripsThroughDecode() { // task 10
        assertBinaryRoundTrip(Oids.INT2, (short) -12345);
        assertBinaryRoundTrip(Oids.INT2, Short.MIN_VALUE);
        assertBinaryRoundTrip(Oids.INT2, Short.MAX_VALUE);
        assertBinaryRoundTrip(Oids.INT4, 0);
        assertBinaryRoundTrip(Oids.INT4, Integer.MIN_VALUE);
        assertBinaryRoundTrip(Oids.INT4, Integer.MAX_VALUE);
        assertBinaryRoundTrip(Oids.INT8, 9_000_000_000L);
        assertBinaryRoundTrip(Oids.INT8, Long.MIN_VALUE);
        assertBinaryRoundTrip(Oids.INT8, Long.MAX_VALUE);
        assertBinaryRoundTrip(Oids.FLOAT4, 3.14f);
        assertBinaryRoundTrip(Oids.FLOAT4, -0.0f);
        assertBinaryRoundTrip(Oids.FLOAT8, Math.PI);
        assertBinaryRoundTrip(Oids.FLOAT8, -1.5d);
        assertBinaryRoundTrip(Oids.BOOL, true);
        assertBinaryRoundTrip(Oids.BOOL, false);
    }

    @Test
    void numericOutsideTheServerRangeIsRefused() {
        @SuppressWarnings("unchecked")
        Codec<Object> numeric = (Codec<Object>) registry.forOid(Oids.NUMERIC);
        // 1e131072 would wrap weight to -32768 and 999999.99e-262144 dscale to 2: both store another value.
        for (String text : new String[] {"1e131072", "999999.99e-262144", "1e100000000", "-1e-16384"}) {
            BigDecimal value = new BigDecimal(text);
            assertThrows(PgException.class, () -> numeric.encodeBinary(value, context), text);
            assertThrows(PgException.class, () -> numeric.encodeText(value, context), text);
        }
    }

    @Test
    void numericAtTheServerLimitsRoundTrips() {
        assertBinaryRoundTrip(Oids.NUMERIC, new BigDecimal("1e-16383"));
    }

    @Test
    void numericBinaryParameterRoundTripsThroughDecode() { // P4, N5.7: numeric now binds in binary
        Codec<?> numeric = registry.forOid(Oids.NUMERIC);
        assertTrue(numeric.prefersBinaryParameter());
        // Edge cases: zero, integers, fractions of every scale, sign, group boundaries, trailing
        // zeros carried by dscale, sub-group and multi-group magnitudes, and large/high-precision.
        String[] cases = {
            "0",
            "0.00",
            "1",
            "-1",
            "10",
            "100",
            "1000",
            "10000",
            "99999999",
            "1.5",
            "-1.5",
            "0.1",
            "0.0001",
            "0.00001",
            "12345.6789",
            "-12345.6789",
            "1.50",
            "1.0000",
            "0.10000",
            "10000.0001",
            "9999.9999",
            "123456789012345678901234567890",
            "-98765432109876543210.123456789",
            "0.000000000000001",
            "1000000000000000000000",
            "3.14159265358979323846"
        };
        for (String s : cases) {
            BigDecimal value = new BigDecimal(s);
            byte[] bytes = ((Codec<Object>) numeric).encodeBinary(value, context);
            BigDecimal decoded = (BigDecimal) decodeBinary(Oids.NUMERIC, bytes);
            // Decode normalizes to the display scale; compare numerically and on that scale.
            assertEquals(0, value.compareTo(decoded), "value round trip for " + s);
            assertEquals(Math.max(0, value.scale()), decoded.scale(), "dscale for " + s);
        }
    }

    @Test
    void numericBinaryParameterMatchesTheHandBuiltWireForm() { // pins the canonical byte layout
        // 12345.6789 -> ndigits=3, weight=1, sign=+, dscale=4, digits [1, 2345, 6789].
        byte[] expected = shorts(3, 1, 0x0000, 4, 1, 2345, 6789);
        byte[] actual =
                ((Codec<Object>) registry.forOid(Oids.NUMERIC)).encodeBinary(new BigDecimal("12345.6789"), context);
        assertArrayEquals(expected, actual);
    }

    private static byte[] shorts(int... values) {
        byte[] out = new byte[values.length * 2];
        for (int i = 0; i < values.length; i++) {
            out[i * 2] = (byte) (values[i] >> 8);
            out[i * 2 + 1] = (byte) values[i];
        }
        return out;
    }

    @Test
    void uuidBinaryParameterRoundTripsThroughDecode() { // P4
        assertBinaryRoundTrip(Oids.UUID, java.util.UUID.fromString("a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11"));
        assertBinaryRoundTrip(Oids.UUID, new java.util.UUID(0L, 0L));
        assertBinaryRoundTrip(Oids.UUID, new java.util.UUID(-1L, -1L));
    }

    @Test
    void binaryTemporalParameterEncoding() {
        // timestamp: exact microsecond round-trip through the codec's own binary decoder.
        assertBinaryRoundTrip(Oids.TIMESTAMP, LocalDateTime.of(2024, 1, 15, 12, 34, 56, 123_456_000));
        assertBinaryRoundTrip(Oids.TIMESTAMP, LocalDateTime.of(1999, 12, 31, 23, 59, 59)); // before the epoch
        assertBinaryRoundTrip(Oids.TIMESTAMP, LocalDateTime.MAX);
        assertBinaryRoundTrip(Oids.TIMESTAMP, LocalDateTime.MIN);
        // timestamptz round-trips exactly at a UTC offset (the default context's zone): the binary form
        // is offset-less and decode renders in the session zone.
        assertBinaryRoundTrip(Oids.TIMESTAMPTZ, OffsetDateTime.of(2024, 1, 15, 12, 34, 56, 0, ZoneOffset.UTC));
        assertBinaryRoundTrip(Oids.TIMESTAMPTZ, OffsetDateTime.MAX);
        assertBinaryRoundTrip(Oids.TIMESTAMPTZ, OffsetDateTime.MIN);
    }

    @Test
    @SuppressWarnings("unchecked")
    void binaryTimestamptzEncodeIsOffsetIndependent() {
        // The same instant in two offsets must encode to identical bytes -- the server stores UTC.
        Codec<Object> codec = (Codec<Object>) registry.forOid(Oids.TIMESTAMPTZ);
        OffsetDateTime utc = OffsetDateTime.of(2024, 7, 1, 12, 0, 0, 0, ZoneOffset.UTC);
        OffsetDateTime edt = utc.withOffsetSameInstant(ZoneOffset.ofHours(-4));
        assertArrayEquals(codec.encodeBinary(utc, context), codec.encodeBinary(edt, context));
    }

    @Test
    void textOnlyTypesDoNotPreferBinaryParameters() { // task 10; numeric/uuid added binary in P4
        // Types with no binary parameter encoder stay text: strings and bytea. numeric and uuid
        // now bind in binary (P4) -- their encoders are round-tripped above.
        assertFalse(registry.forType(String.class).prefersBinaryParameter());
        assertFalse(registry.forType(byte[].class).prefersBinaryParameter());
    }

    @Test
    void decodesIntegerFamily() {
        assertEquals((short) 7, decode(Oids.INT2, "7"));
        assertEquals(42, decode(Oids.INT4, "42"));
        assertEquals(9001L, decode(Oids.INT8, "9001"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void primaryOidMatchesFirstDeclaredOid() {
        // N5.7 P10: AbstractCodec (the hot bind-path codecs) returns the first OID without cloning.
        for (Object sample : new Object[] {(short) 7, 42, 9001L, true, 1.5d}) {
            Codec<Object> codec = (Codec<Object>) registry.forType(sample.getClass());
            assertEquals(codec.oids()[0], codec.primaryOid(), sample.getClass().getSimpleName() + " primaryOid");
        }
        assertEquals(Oids.INT4, registry.forType(Integer.class).primaryOid());
    }

    @Test
    void primaryOidDefaultFallsBackToFirstOidOrUnspecified() {
        // A Codec implemented directly (not via AbstractCodec) uses the interface default.
        Codec<String> noOids = new Codec<>() {
            @Override
            public Class<String> javaType() {
                return String.class;
            }

            @Override
            public int[] oids() {
                return new int[0];
            }

            @Override
            public String decode(ByteSlice value, int formatCode, CodecContext c) {
                return "";
            }

            @Override
            public byte[] encodeText(String value, CodecContext c) {
                return new byte[0];
            }
        };
        assertEquals(Oids.UNSPECIFIED, noOids.primaryOid(), "no declared OID -> unspecified");

        Codec<String> twoOids = new Codec<>() {
            @Override
            public Class<String> javaType() {
                return String.class;
            }

            @Override
            public int[] oids() {
                return new int[] {Oids.TEXT, Oids.VARCHAR};
            }

            @Override
            public String decode(ByteSlice value, int formatCode, CodecContext c) {
                return "";
            }

            @Override
            public byte[] encodeText(String value, CodecContext c) {
                return new byte[0];
            }
        };
        assertEquals(Oids.TEXT, twoOids.primaryOid(), "first declared OID");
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

    /** Builds a PostgreSQL binary numeric payload from its header fields and base-10000 digits. */
    private static byte[] numericBinary(int ndigits, int weight, int sign, int dscale, int... digits) {
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(8 + digits.length * 2);
        buf.putShort((short) ndigits)
                .putShort((short) weight)
                .putShort((short) sign)
                .putShort((short) dscale);
        for (int d : digits) {
            buf.putShort((short) d);
        }
        return buf.array();
    }

    @Test
    void decodesNumericBinary() {
        // N5.5: value = digits (base-10000, MSB first) scaled by weight, shown at dscale places.
        assertEquals(new BigDecimal("1.5"), decodeBinary(Oids.NUMERIC, numericBinary(2, 0, 0x0000, 1, 1, 5000)));
        assertEquals(
                new BigDecimal("-12345.678"),
                decodeBinary(Oids.NUMERIC, numericBinary(3, 1, 0x4000, 3, 1, 2345, 6780)));
        assertEquals(new BigDecimal("0.0001"), decodeBinary(Oids.NUMERIC, numericBinary(1, -1, 0x0000, 4, 1)));
        assertEquals(new BigDecimal("10000"), decodeBinary(Oids.NUMERIC, numericBinary(1, 1, 0x0000, 0, 1)));
        // Zero, including a display-scaled zero.
        assertEquals(new BigDecimal("0"), decodeBinary(Oids.NUMERIC, numericBinary(0, 0, 0x0000, 0)));
        assertEquals(new BigDecimal("0.00"), decodeBinary(Oids.NUMERIC, numericBinary(0, 0, 0x0000, 2)));
        // Wide value (>4 digits) exercises the BigInteger path: 1 0002 0003 0004 0005 (base 10000).
        assertEquals(
                new BigDecimal("10002000300040005"),
                decodeBinary(Oids.NUMERIC, numericBinary(5, 4, 0x0000, 0, 1, 2, 3, 4, 5)));
    }

    @Test
    void numericBinaryMatchesTextDecode() {
        // The binary and text paths must produce equal BigDecimals (value and scale) for the same value.
        assertEquals(
                decode(Oids.NUMERIC, "3.14159"),
                decodeBinary(Oids.NUMERIC, numericBinary(3, 0, 0x0000, 5, 3, 1415, 9000)));
    }

    @Test
    void numericBinaryRejectsNonFinite() {
        assertThrows(PgException.class, () -> decodeBinary(Oids.NUMERIC, numericBinary(0, 0, 0xC000, 0))); // NaN
        assertThrows(PgException.class, () -> decodeBinary(Oids.NUMERIC, numericBinary(0, 0, 0xD000, 0))); // +Inf
        assertThrows(PgException.class, () -> decodeBinary(Oids.NUMERIC, numericBinary(0, 0, 0xF000, 0))); // -Inf
    }

    @Test
    void numericBinaryRejectsDigitsExceedingTheDeclaredScaleAsPgException() {
        // F3: digits [1234, 5678] with weight 0 carry natural scale 4 but declare dscale 2; a
        // well-formed server never sends this, so it must surface as a PgException (decoders
        // never crash on malformed input with a non-driver type), not a raw ArithmeticException.
        PgException e = assertThrows(
                PgException.class, () -> decodeBinary(Oids.NUMERIC, numericBinary(2, 0, 0x0000, 2, 1234, 5678)));
        assertTrue(e.getMessage().contains("malformed binary numeric"), e.getMessage());
    }

    @Test
    void decodesByteaHex() {
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, (byte[])
                decode(Oids.BYTEA, "\\xdeadbeef"));
    }

    @Test
    void decodesByteaEscape() {
        // Legacy bytea_output=escape format: printable bytes pass through literally,
        // "\\" is an escaped backslash, and "\nnn" is an octal-escaped byte.
        assertArrayEquals(new byte[0], (byte[]) decode(Oids.BYTEA, ""));
        assertArrayEquals("abc".getBytes(StandardCharsets.US_ASCII), (byte[]) decode(Oids.BYTEA, "abc"));
        assertArrayEquals(new byte[] {'\\'}, (byte[]) decode(Oids.BYTEA, "\\\\"));
        // \000 and \377 span the full octal byte range (0x00 and 0xFF).
        assertArrayEquals(new byte[] {0x00, (byte) 0xFF}, (byte[]) decode(Oids.BYTEA, "\\000\\377"));
        // Postgres escapes a NUL, backslash, and high byte while leaving printable ASCII alone.
        assertArrayEquals(
                new byte[] {'a', 0x00, '\\', (byte) 0x80, 'z'}, (byte[]) decode(Oids.BYTEA, "a\\000\\\\\\200z"));
        // A backslash not followed by another backslash or an octal digit is kept literally.
        assertArrayEquals(new byte[] {'\\', 'n'}, (byte[]) decode(Oids.BYTEA, "\\n"));
        // A trailing backslash with no following character is emitted as-is.
        assertArrayEquals(new byte[] {'x', '\\'}, (byte[]) decode(Oids.BYTEA, "x\\"));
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
    void encodesBcYearsInEraForm() { // N1.21: PostgreSQL rejects ISO signed/zero years
        assertEquals("0044-03-15 BC", encode(LocalDate.of(-43, 3, 15)));
        // ISO proleptic year 0 is 1 BC.
        assertEquals("0001-01-01 BC", encode(LocalDate.of(0, 1, 1)));
        // Wide BC years keep their full digits.
        assertEquals("10000-06-01 BC", encode(LocalDate.of(-9999, 6, 1)));
        assertEquals("0044-03-15 12:00 BC", encode(LocalDateTime.of(-43, 3, 15, 12, 0, 0)));
        assertEquals("0044-03-15 12:00:30.500 BC", encode(LocalDateTime.of(-43, 3, 15, 12, 0, 30, 500_000_000)));
        assertEquals(
                "0044-03-15 12:00+02:00 BC",
                encode(OffsetDateTime.of(LocalDateTime.of(-43, 3, 15, 12, 0, 0), ZoneOffset.ofHours(2))));
        // The UTC offset renders as an explicit +00:00, not ISO's bare 'Z'.
        assertEquals(
                "0001-12-31 23:59+00:00 BC",
                encode(OffsetDateTime.of(LocalDateTime.of(0, 12, 31, 23, 59, 0), ZoneOffset.UTC)));
    }

    @Test
    void encodesWideAdYearsUnsigned() { // F1: PostgreSQL rejects ISO-8601's '+' on 5+ digit years
        assertEquals("10000-01-01", encode(LocalDate.of(10000, 1, 1)));
        assertEquals("10000-01-01 00:00", encode(LocalDateTime.of(10000, 1, 1, 0, 0)));
        assertEquals("10000-01-01 12:30:15", encode(LocalDateTime.of(10000, 1, 1, 12, 30, 15)));
        assertEquals(
                "10000-01-01 12:00+02:00",
                encode(OffsetDateTime.of(LocalDateTime.of(10000, 1, 1, 12, 0, 0), ZoneOffset.ofHours(2))));
        // The UTC offset renders as an explicit +00:00, not ISO's bare 'Z'.
        assertEquals(
                "10000-01-01 12:00+00:00",
                encode(OffsetDateTime.of(LocalDateTime.of(10000, 1, 1, 12, 0, 0), ZoneOffset.UTC)));
        // The 4-digit fast path is untouched.
        assertEquals("9999-12-31", encode(LocalDate.of(9999, 12, 31)));
    }

    @Test
    void wideAdYearsRoundTripThroughEncodeAndDecode() { // F1
        LocalDate date = LocalDate.of(10000, 1, 1);
        assertEquals(date, decode(Oids.DATE, encode(date)));
        LocalDateTime ts = LocalDateTime.of(123456, 7, 8, 9, 10, 11);
        assertEquals(ts, decode(Oids.TIMESTAMP, encode(ts)));
        OffsetDateTime tstz = OffsetDateTime.of(LocalDateTime.of(10000, 1, 1, 12, 0, 0), ZoneOffset.ofHours(2));
        assertEquals(tstz, decode(Oids.TIMESTAMPTZ, encode(tstz)));
    }

    @Test
    void timestampTextDecodeAcceptsEveryFractionWidthAndOptionalSeconds() {
        // The hand-rolled parser (N5.7, replacing DateTimeFormatter) must accept the full grammar
        // PostgreSQL and our own wide-year/BC encode emit: 0..9 fraction digits, and the seconds
        // that LocalTime.toString drops when zero.
        assertEquals(LocalDateTime.of(2026, 7, 23, 14, 25, 48), decode(Oids.TIMESTAMP, "2026-07-23 14:25:48"));
        assertEquals(
                LocalDateTime.of(2026, 7, 23, 14, 25, 48, 100_000_000),
                decode(Oids.TIMESTAMP, "2026-07-23 14:25:48.1"));
        assertEquals(
                LocalDateTime.of(2026, 7, 23, 14, 25, 48, 130_861_000),
                decode(Oids.TIMESTAMP, "2026-07-23 14:25:48.130861"));
        assertEquals(
                LocalDateTime.of(2026, 7, 23, 14, 25, 48, 123_456_789),
                decode(Oids.TIMESTAMP, "2026-07-23 14:25:48.123456789"));
        // Missing seconds (our wide-year/BC encode via LocalTime.toString when seconds are zero).
        assertEquals(LocalDateTime.of(10000, 1, 1, 12, 0, 0), decode(Oids.TIMESTAMP, "10000-01-01 12:00"));
        // Short zero-padded years and the 24:00:00 end-of-day time still work.
        assertEquals(LocalDateTime.of(999, 12, 31, 23, 59, 59), decode(Oids.TIMESTAMP, "0999-12-31 23:59:59"));
        assertEquals(LocalTime.MAX, decode(Oids.TIME, "24:00:00"));
        assertEquals(LocalTime.of(4, 5, 6, 123_456_000), decode(Oids.TIME, "04:05:06.123456"));
    }

    @Test
    void malformedTemporalTextFailsLoudlyWithoutCrashing() {
        // Truncated / non-digit / trailing-garbage input must throw a clean DateTimeException, not
        // a StringIndexOutOfBounds or an over-allocation (the value can be attacker-supplied).
        for (String bad : new String[] {
            "",
            "2026",
            "2026-07",
            "2026-07-23",
            "2026-07-23 14",
            "2026-07-23 14:25:xx",
            "2026-07-23 14:25:48.",
            "2026-07-23 14:25:48.1234567890",
            "2026-07-23 14:25:48Z",
            "not-a-date",
            "2026-07-23T14:25:48"
        }) {
            assertThrows(RuntimeException.class, () -> decode(Oids.TIMESTAMP, bad), bad);
        }
    }

    @Test
    void bcValuesRoundTripThroughEncodeAndDecode() { // N1.21: read-modify-write must not fail
        LocalDate date = LocalDate.of(-43, 3, 15);
        assertEquals(date, decode(Oids.DATE, encode(date)));
        LocalDate yearZero = LocalDate.of(0, 1, 1);
        assertEquals(yearZero, decode(Oids.DATE, encode(yearZero)));
        LocalDateTime timestamp = LocalDateTime.of(-43, 3, 15, 12, 0, 56);
        assertEquals(timestamp, decode(Oids.TIMESTAMP, encode(timestamp)));
        OffsetDateTime timestamptz = OffsetDateTime.of(LocalDateTime.of(-43, 3, 15, 12, 0, 56), ZoneOffset.ofHours(2));
        assertEquals(timestamptz, decode(Oids.TIMESTAMPTZ, encode(timestamptz)));
        // AD values keep the plain ISO fast path.
        assertEquals("2024-01-15", encode(LocalDate.of(2024, 1, 15)));
    }

    @Test
    void binaryTextValueMatchesTextWireForm() { // N1.21: getString parity across wire formats
        // bool renders the text wire token, not Boolean.toString().
        assertEquals("t", textValueBinary(Oids.BOOL, new byte[] {1}));
        assertEquals("f", textValueBinary(Oids.BOOL, new byte[] {0}));
        // date: plain ISO for AD, unsigned wide years, era BC, infinity tokens.
        assertEquals("2024-01-15", textValueBinary(Oids.DATE, dateBinary(LocalDate.of(2024, 1, 15))));
        assertEquals("10000-01-01", textValueBinary(Oids.DATE, dateBinary(LocalDate.of(10000, 1, 1))));
        assertEquals("0044-03-15 BC", textValueBinary(Oids.DATE, dateBinary(LocalDate.of(-43, 3, 15))));
        assertEquals("infinity", textValueBinary(Oids.DATE, int4(Integer.MAX_VALUE)));
        assertEquals("-infinity", textValueBinary(Oids.DATE, int4(Integer.MIN_VALUE)));
        // timestamp: space separator, seconds always present, micros fraction trimmed.
        assertEquals(
                "2024-01-15 12:34:56",
                textValueBinary(Oids.TIMESTAMP, timestampBinary(LocalDateTime.of(2024, 1, 15, 12, 34, 56))));
        assertEquals(
                "2024-01-15 12:00:00",
                textValueBinary(Oids.TIMESTAMP, timestampBinary(LocalDateTime.of(2024, 1, 15, 12, 0))));
        assertEquals(
                "2024-01-15 12:34:56.5",
                textValueBinary(
                        Oids.TIMESTAMP, timestampBinary(LocalDateTime.of(2024, 1, 15, 12, 34, 56, 500_000_000))));
        assertEquals(
                "0044-03-15 12:00:00 BC",
                textValueBinary(Oids.TIMESTAMP, timestampBinary(LocalDateTime.of(-43, 3, 15, 12, 0))));
        assertEquals("infinity", textValueBinary(Oids.TIMESTAMP, int8(Long.MAX_VALUE)));
        assertEquals("-infinity", textValueBinary(Oids.TIMESTAMP, int8(Long.MIN_VALUE)));
        // time: seconds always present, fraction trimmed, 24:00:00 preserved.
        assertEquals("12:00:00", textValueBinary(Oids.TIME, int8(12L * 3600 * 1_000_000)));
        assertEquals(
                "12:34:56.789", textValueBinary(Oids.TIME, int8(((12L * 3600 + 34 * 60 + 56) * 1_000_000) + 789_000)));
        assertEquals("24:00:00", textValueBinary(Oids.TIME, int8(86_400_000_000L)));
    }

    @Test
    void textFormatTextValuePassesServerTextThrough() { // N1.21: the text branch stays untouched
        Codec<?> bool = registry.forOid(Oids.BOOL);
        byte[] t = "t".getBytes(StandardCharsets.US_ASCII);
        assertEquals("t", bool.textValue(new ByteSlice(t, 0, t.length), ProtocolConstants.FORMAT_TEXT, context));
        Codec<?> timestamp = registry.forOid(Oids.TIMESTAMP);
        byte[] ts = "2024-01-15 12:34:56".getBytes(StandardCharsets.US_ASCII);
        assertEquals(
                "2024-01-15 12:34:56",
                timestamp.textValue(new ByteSlice(ts, 0, ts.length), ProtocolConstants.FORMAT_TEXT, context));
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
    void intervalComponentsOutsideIntRangeFailLoudly() { // N1.21: no silent clamp, no raw NFE
        // PostgreSQL's int8-microsecond time field can exceed the int hour range this driver holds.
        PgException hours = assertThrows(PgException.class, () -> decode(Oids.INTERVAL, "PT2562047788H"));
        assertTrue(hours.getMessage().contains("2562047788H"), hours.getMessage());
        // The old double-based seconds parse silently clamped this to Integer.MAX_VALUE.
        assertThrows(PgException.class, () -> decode(Oids.INTERVAL, "PT99999999999S"));
        assertThrows(PgException.class, () -> decode(Oids.INTERVAL, "P99999999999Y"));
        assertThrows(PgException.class, () -> decode(Oids.INTERVAL, "PT1.2.3S"));
        // In-range values still parse, including fractions and negatives.
        assertEquals(
                new PgInterval(0, 0, 0, Integer.MAX_VALUE, 0, 0, 0),
                decode(Oids.INTERVAL, "PT" + Integer.MAX_VALUE + "H"));
        assertEquals(new PgInterval(0, 0, 0, 0, 0, -1, -500_000), decode(Oids.INTERVAL, "PT-1.5S"));
        // A seventh fractional digit rounds into the microseconds.
        assertEquals(new PgInterval(0, 0, 0, 0, 0, 0, 123_457), decode(Oids.INTERVAL, "PT0.12345678S"));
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
    void intervalWriteThroughMatchesEncodeText() { // N5.7: the allocation-free encodeTextTo
        Codec<?> interval = registry.forOid(Oids.INTERVAL);
        // The write-through encoder must produce byte-for-byte the ISO-8601 text across every field
        // shape encodeAsText covers: whole seconds, each fraction width, sign, and the all-zero form.
        PgInterval[] cases = {
            new PgInterval(1, 2, 3, 4, 5, 6, 0),
            PgInterval.ZERO,
            new PgInterval(0, 0, 0, 0, 0, 1, 500_000),
            new PgInterval(0, 0, 0, 0, 0, 0, 500_000),
            new PgInterval(0, 0, 0, 0, 0, -1, -500_000),
            new PgInterval(-2, -11, -15, -4, -5, -6, -123_456),
            new PgInterval(0, 0, 0, 0, 0, 0, 1), // smallest fraction (0.000001)
            new PgInterval(0, 0, 0, 0, 0, 9, 999_999)
        };
        @SuppressWarnings("unchecked")
        Codec<Object> typed = (Codec<Object>) interval;
        for (PgInterval value : cases) {
            String expected = new String(typed.encodeText(value, context), StandardCharsets.US_ASCII);
            assertWriteThroughMatchesEncodeText(interval, value, expected);
        }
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
    void decodesBinaryUuid() {
        UUID uuid = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        byte[] bytes = {
            0x00,
            0x11,
            0x22,
            0x33,
            0x44,
            0x55,
            0x66,
            0x77,
            (byte) 0x88,
            (byte) 0x99,
            (byte) 0xAA,
            (byte) 0xBB,
            (byte) 0xCC,
            (byte) 0xDD,
            (byte) 0xEE,
            (byte) 0xFF
        };
        assertEquals(uuid, decodeBinary(Oids.UUID, bytes));
    }

    @Test
    void decodesBinaryDate() {
        assertEquals(LocalDate.of(2000, 1, 1), decodeBinary(Oids.DATE, intBytes(0)));
        int days = (int) (LocalDate.of(2024, 1, 15).toEpochDay()
                - LocalDate.of(2000, 1, 1).toEpochDay());
        assertEquals(LocalDate.of(2024, 1, 15), decodeBinary(Oids.DATE, intBytes(days)));
        // +/-infinity sentinels.
        assertEquals(LocalDate.MAX, decodeBinary(Oids.DATE, intBytes(Integer.MAX_VALUE)));
        assertEquals(LocalDate.MIN, decodeBinary(Oids.DATE, intBytes(Integer.MIN_VALUE)));
    }

    @Test
    void decodesBinaryTime() {
        assertEquals(LocalTime.MIDNIGHT, decodeBinary(Oids.TIME, longBytes(0L)));
        long micros = LocalTime.of(12, 34, 56).toNanoOfDay() / 1_000L;
        assertEquals(LocalTime.of(12, 34, 56), decodeBinary(Oids.TIME, longBytes(micros)));
        // one microsecond past midnight.
        assertEquals(LocalTime.of(0, 0, 0, 1_000), decodeBinary(Oids.TIME, longBytes(1L)));
    }

    @Test
    void decodesTime2400AsLocalTimeMax() { // analysis-005 F3
        // 24:00:00 is a legal PostgreSQL time value one tick past LocalTime's range; it maps to
        // MAX (pgjdbc parity) on the binary, text, and timetz text paths instead of throwing.
        assertEquals(LocalTime.MAX, decodeBinary(Oids.TIME, longBytes(86_400_000_000L)));
        assertEquals(LocalTime.MAX, decode(Oids.TIME, "24:00:00"));
        assertEquals(OffsetTime.of(LocalTime.MAX, ZoneOffset.UTC), decode(Oids.TIMETZ, "24:00:00+00"));
        // The last representable microsecond still decodes exactly.
        assertEquals(LocalTime.MAX.minusNanos(999), decodeBinary(Oids.TIME, longBytes(86_400_000_000L - 1)));
    }

    @Test
    void decodesBinaryTimestamp() {
        assertEquals(LocalDateTime.of(2000, 1, 1, 0, 0, 0), decodeBinary(Oids.TIMESTAMP, longBytes(0L)));
        long micros = Duration.between(LocalDateTime.of(2000, 1, 1, 0, 0), LocalDateTime.of(2024, 1, 15, 12, 34, 56))
                        .toNanos()
                / 1_000L;
        assertEquals(LocalDateTime.of(2024, 1, 15, 12, 34, 56), decodeBinary(Oids.TIMESTAMP, longBytes(micros)));
        // +/-infinity sentinels.
        assertEquals(LocalDateTime.MAX, decodeBinary(Oids.TIMESTAMP, longBytes(Long.MAX_VALUE)));
        assertEquals(LocalDateTime.MIN, decodeBinary(Oids.TIMESTAMP, longBytes(Long.MIN_VALUE)));
    }

    @Test
    void decodesBinaryTimestamptz() {
        // Binary timestamptz is offset-less UTC micros since 2000-01-01; the default context's UTC
        // session zone renders it at +00.
        assertEquals(
                OffsetDateTime.of(2000, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC),
                decodeBinary(Oids.TIMESTAMPTZ, longBytes(0L)));
        assertEquals(
                OffsetDateTime.of(2024, 1, 15, 12, 34, 56, 0, ZoneOffset.UTC),
                decodeBinary(Oids.TIMESTAMPTZ, longBytes(epochMicros(LocalDateTime.of(2024, 1, 15, 12, 34, 56)))));
        // +/-infinity sentinels.
        assertEquals(OffsetDateTime.MAX, decodeBinary(Oids.TIMESTAMPTZ, longBytes(Long.MAX_VALUE)));
        assertEquals(OffsetDateTime.MIN, decodeBinary(Oids.TIMESTAMPTZ, longBytes(Long.MIN_VALUE)));
    }

    @Test
    void binaryTimestamptzRendersInSessionZone() {
        // The binary form carries no offset; the decoder renders the instant in the session zone so
        // the OffsetDateTime matches the offset the server prints in its session-timezone text form.
        CodecContext newYork = new CodecContext(StandardCharsets.UTF_8, true, ZoneId.of("America/New_York"));
        Codec<?> codec = registry.forOid(Oids.TIMESTAMPTZ);
        // 2024-07-01 12:00:00Z is 08:00-04:00 in New York (EDT).
        byte[] summer = longBytes(epochMicros(LocalDateTime.of(2024, 7, 1, 12, 0, 0)));
        assertEquals(
                OffsetDateTime.of(2024, 7, 1, 8, 0, 0, 0, ZoneOffset.ofHours(-4)),
                codec.decode(new ByteSlice(summer, 0, 8), ProtocolConstants.FORMAT_BINARY, newYork));
        // 2024-01-01 12:00:00Z is 07:00-05:00 in New York (EST).
        byte[] winter = longBytes(epochMicros(LocalDateTime.of(2024, 1, 1, 12, 0, 0)));
        assertEquals(
                OffsetDateTime.of(2024, 1, 1, 7, 0, 0, 0, ZoneOffset.ofHours(-5)),
                codec.decode(new ByteSlice(winter, 0, 8), ProtocolConstants.FORMAT_BINARY, newYork));
    }

    @Test
    void rejectsWrongLengthBinaryFixedWidthValue() {
        assertThrows(PgException.class, () -> decodeBinary(Oids.INT4, new byte[] {0, 1}));
    }

    private static byte[] intBytes(int v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    /** Microseconds from the 2000-01-01 UTC epoch to the given UTC wall-clock time (binary timestamptz). */
    private static long epochMicros(LocalDateTime utcWallTime) {
        return Duration.between(
                                LocalDateTime.of(2000, 1, 1, 0, 0).toInstant(ZoneOffset.UTC),
                                utcWallTime.toInstant(ZoneOffset.UTC))
                        .toNanos()
                / 1_000L;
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
