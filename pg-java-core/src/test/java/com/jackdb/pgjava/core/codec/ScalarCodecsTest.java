package com.jackdb.pgjava.core.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jackdb.pgjava.core.PgInterval;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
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

    @Test
    void decodesIntegerFamily() {
        assertEquals((short) 7, decode(Oids.INT2, "7"));
        assertEquals(42, decode(Oids.INT4, "42"));
        assertEquals(9001L, decode(Oids.INT8, "9001"));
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
    void decodesUuidAndJson() {
        UUID uuid = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        assertEquals(uuid, decode(Oids.UUID, uuid.toString()));
        assertEquals("{\"a\": 1}", decode(Oids.JSONB, "{\"a\": 1}"));
        assertEquals("10.0.0.1/32", decode(Oids.INET, "10.0.0.1/32"));
    }
}
