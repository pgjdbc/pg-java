package com.jackdb.pgjava.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArrayCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    @SuppressWarnings("unchecked")
    private List<Object> decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return (List<Object>) registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    @Test
    void decodesIntArray() {
        assertEquals(List.of(1, 2, 3), decode(Oids.INT4_ARRAY, "{1,2,3}"));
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
    void skipsDimensionPrefix() {
        assertEquals(List.of(7, 8, 9), decode(Oids.INT4_ARRAY, "[-1:1]={7,8,9}"));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void encodesArrayLiteral() {
        Codec codec = registry.forOid(Oids.TEXT_ARRAY);
        byte[] encoded = codec.encodeText(List.of("a", "b,c"), context);
        assertEquals("{a,\"b,c\"}", new String(encoded, StandardCharsets.UTF_8));
    }
}
