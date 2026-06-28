package com.jackdb.pgjava.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.PgMultirange;
import com.jackdb.pgjava.core.PgRange;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class RangeCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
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
}
