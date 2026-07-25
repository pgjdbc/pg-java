package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgMultirange;
import org.postgresql.client.core.PgRange;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

class RangeCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    @SuppressWarnings("unchecked")
    private String encode(int oid, Object value) {
        Codec<Object> codec = (Codec<Object>) registry.forOid(oid);
        return new String(codec.encodeText(value, context), StandardCharsets.UTF_8);
    }

    @Test
    void decodesIntRange() {
        PgRange<?> range = (PgRange<?>) decode(Oids.INT4RANGE, "[1,10)");
        assertEquals(1, range.lower());
        assertTrue(range.isLowerInclusive());
        assertEquals(10, range.upper());
        assertEquals(false, range.isUpperInclusive());
    }

    @Test
    void decodesEmptyRange() {
        assertTrue(((PgRange<?>) decode(Oids.INT4RANGE, "empty")).isEmpty());
    }

    @Test
    void decodesUnboundedRange() {
        PgRange<?> range = (PgRange<?>) decode(Oids.INT8RANGE, "(,100]");
        assertNull(range.lower());
        assertEquals(100L, range.upper());
        assertTrue(range.isUpperInclusive());
    }

    @Test
    void decodesDateRange() {
        PgRange<?> range = (PgRange<?>) decode(Oids.DATERANGE, "[2024-01-01,2024-12-31)");
        assertEquals(LocalDate.of(2024, 1, 1), range.lower());
        assertEquals(LocalDate.of(2024, 12, 31), range.upper());
    }

    @Test
    void decodesMultirange() {
        PgMultirange<?> multirange = (PgMultirange<?>) decode(Oids.INT4MULTIRANGE, "{[1,5),[10,20)}");
        assertEquals(2, multirange.size());
        assertEquals(1, multirange.ranges().get(0).lower());
        assertEquals(10, multirange.ranges().get(1).lower());
    }

    @Test
    void decodesEmptyMultirange() {
        assertEquals(0, ((PgMultirange<?>) decode(Oids.NUMMULTIRANGE, "{}")).size());
    }

    @Test
    void encodesIntRange() {
        assertEquals("[1,10)", encode(Oids.INT4RANGE, new PgRange<>(1, true, 10, false)));
    }

    @Test
    void encodesEmptyAndUnboundedRanges() {
        assertEquals("empty", encode(Oids.INT4RANGE, PgRange.empty()));
        assertEquals("(,100]", encode(Oids.INT8RANGE, new PgRange<>(null, false, 100L, true)));
        assertEquals("[1,)", encode(Oids.INT4RANGE, new PgRange<>(1, true, null, false)));
    }

    @Test
    void encodesDateRange() {
        assertEquals(
                "[2024-01-01,2024-12-31)",
                encode(
                        Oids.DATERANGE,
                        new PgRange<>(LocalDate.of(2024, 1, 1), true, LocalDate.of(2024, 12, 31), false)));
    }

    @Test
    void encodesMultirange() {
        PgMultirange<Integer> multirange =
                new PgMultirange<>(List.of(new PgRange<>(1, true, 5, false), new PgRange<>(10, true, 20, false)));
        assertEquals("{[1,5),[10,20)}", encode(Oids.INT4MULTIRANGE, multirange));
    }

    @Test
    void encodesTimestampRangeThroughElementCodec() {
        PgRange<LocalDateTime> range = new PgRange<>(
                LocalDateTime.of(2024, 1, 1, 12, 0, 0), true, LocalDateTime.of(2024, 1, 2, 12, 0, 0), false);
        // Bounds are rendered by the timestamp element codec (ISO-8601 form).
        assertEquals("[2024-01-01T12:00,2024-01-02T12:00)", encode(Oids.TSRANGE, range));
    }

    @Test
    void rangeEncodeRoundTrips() {
        PgRange<Integer> range = new PgRange<>(3, true, 9, true);
        assertEquals(range, decode(Oids.INT4RANGE, encode(Oids.INT4RANGE, range)));
    }
}
