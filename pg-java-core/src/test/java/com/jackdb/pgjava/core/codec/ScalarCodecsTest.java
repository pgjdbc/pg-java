package com.jackdb.pgjava.core.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ScalarCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return registry.forOid(oid).decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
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
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF},
                (byte[]) decode(Oids.BYTEA, "\\xdeadbeef"));
    }

    @Test
    void unknownOidFallsBackToText() {
        assertEquals("hello", decode(9999, "hello"));
    }
}
