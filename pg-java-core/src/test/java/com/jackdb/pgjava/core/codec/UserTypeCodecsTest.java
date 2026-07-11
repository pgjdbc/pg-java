package com.jackdb.pgjava.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class UserTypeCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(Codec<?> codec, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return codec.decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    private String encode(Codec<List> codec, List<Object> attributes) {
        return new String(codec.encodeText(attributes, context), StandardCharsets.UTF_8);
    }

    private Codec<List> textPair(int oid) {
        return UserTypeCodecs.compositeCodec(
                oid, List.of("a", "b"), List.of(registry.forOid(Oids.TEXT), registry.forOid(Oids.TEXT)));
    }

    @Test
    void enumDecodesLabel() {
        assertEquals("active", decode(UserTypeCodecs.enumCodec(99001), "active"));
    }

    @Test
    void domainDecodesAsBase() {
        Codec<?> domain = UserTypeCodecs.domainCodec(99002, registry.forOid(Oids.INT4));
        assertEquals(42, decode(domain, "42"));
    }

    @Test
    void compositeDecodesFields() {
        Codec<?> composite = UserTypeCodecs.compositeCodec(
                99003, List.of("id", "name"), List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.TEXT)));
        assertEquals(List.of(1, "hello"), decode(composite, "(1,hello)"));
    }

    @Test
    void arrayDecodesUserEnumElements() {
        // A user-defined enum[] whose array type is not globally registered (A7-F3): the array codec
        // decodes {sad,ok} to a List of enum-label Strings via the element codec, not raw text.
        Codec<?> enumArray = UserTypeCodecs.arrayCodec(99010, UserTypeCodecs.enumCodec(99001));
        assertEquals(List.of("sad", "ok"), decode(enumArray, "{sad,ok}"));
    }

    @Test
    void arrayDecodesUserCompositeElementsWithNulls() {
        Codec<?> element = UserTypeCodecs.compositeCodec(
                99003, List.of("x", "y"), List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.INT4)));
        Codec<?> compositeArray = UserTypeCodecs.arrayCodec(99011, element);
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) decode(compositeArray, "{\"(1,2)\",NULL}");
        assertEquals(List.of(1, 2), rows.get(0));
        assertNull(rows.get(1));
    }

    @Test
    void compositeEncodesFieldsViaFieldCodecs() {
        Codec<List> composite = UserTypeCodecs.compositeCodec(
                99003, List.of("id", "name"), List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.TEXT)));
        assertEquals("(1,hello)", encode(composite, List.of(1, "hello")));
    }

    @Test
    void compositeEncodeQuotesAndRoundTrips() {
        Codec<List> composite = textPair(99004);
        // A comma, quote, backslash, whitespace, and the empty string all require quoting/escaping.
        String literal = encode(composite, List.of("x,y \"z\" \\w", ""));
        assertEquals("(\"x,y \"\"z\"\" \\\\w\",\"\")", literal);
        // The encoded literal decodes back to the original attribute values.
        assertEquals(List.of("x,y \"z\" \\w", ""), decode(composite, literal));
    }

    @Test
    void compositeEncodesNullFieldAsEmptyToken() {
        Codec<List> composite = UserTypeCodecs.compositeCodec(
                99005, List.of("label", "n"), List.of(registry.forOid(Oids.TEXT), registry.forOid(Oids.INT4)));
        assertEquals("(,7)", encode(composite, Arrays.asList(null, 7)));
    }

    @Test
    void compositeEncodeRejectsWrongAttributeCount() {
        Codec<List> composite = textPair(99006);
        assertThrows(PgException.class, () -> encode(composite, List.of("only-one")));
    }

    @Test
    void compositeHandlesQuotingAndNull() {
        Codec<?> composite = UserTypeCodecs.compositeCodec(
                99004, List.of("a", "b"), List.of(registry.forOid(Oids.TEXT), registry.forOid(Oids.TEXT)));
        @SuppressWarnings("unchecked")
        List<Object> withComma = (List<Object>) decode(composite, "(\"a,b\",x)");
        assertEquals("a,b", withComma.get(0));
        assertEquals("x", withComma.get(1));

        @SuppressWarnings("unchecked")
        List<Object> withNull = (List<Object>) decode(composite, "(,present)");
        assertNull(withNull.get(0));
        assertEquals("present", withNull.get(1));
    }
}
