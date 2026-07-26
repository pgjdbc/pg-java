package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgComposite;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

class UserTypeCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(Codec<?> codec, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return codec.decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    private String encode(Codec<PgComposite> codec, PgComposite value) {
        return new String(codec.encodeText(value, context), StandardCharsets.UTF_8);
    }

    private Codec<PgComposite> textPair(int oid) {
        return UserTypeCodecs.compositeCodec(
                oid, "pair_t", List.of("a", "b"), List.of(registry.forOid(Oids.TEXT), registry.forOid(Oids.TEXT)));
    }

    @Test
    void enumDecodesLabel() {
        assertEquals("active", decode(UserTypeCodecs.enumCodec(99001, "status_t"), "active"));
    }

    @Test
    void domainDecodesAsBase() {
        Codec<?> domain = UserTypeCodecs.domainCodec(99002, "positive_int", registry.forOid(Oids.INT4));
        assertEquals(42, decode(domain, "42"));
    }

    /**
     * An enum and a domain report their own catalog name, not the base type's and not nothing: the
     * lookup that resolved them already had it, and metadata has no other source for it.
     */
    @Test
    void userTypesCarryTheirCatalogName() {
        assertEquals("status_t", UserTypeCodecs.enumCodec(99001, "status_t").typeName());
        assertEquals(
                "positive_int",
                UserTypeCodecs.domainCodec(99002, "positive_int", registry.forOid(Oids.INT4))
                        .typeName());
    }

    @Test
    void compositeDecodesFields() {
        Codec<?> composite = UserTypeCodecs.compositeCodec(
                99003,
                "point_t",
                List.of("id", "name"),
                List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.TEXT)));
        // A composite decodes to the PgComposite carrier: the catalog type name plus the ordered
        // field values, the same shape the bind path accepts.
        assertEquals(new PgComposite("point_t", List.of(1, "hello")), decode(composite, "(1,hello)"));
    }

    @Test
    void arrayDecodesUserEnumElements() {
        // A user-defined enum[] whose array type is not globally registered (A7-F3): the array codec
        // decodes {sad,ok} to a List of enum-label Strings via the element codec, not raw text.
        Codec<?> enumArray = UserTypeCodecs.arrayCodec(99010, UserTypeCodecs.enumCodec(99001, "mood_t"));
        assertEquals(List.of("sad", "ok"), decode(enumArray, "{sad,ok}"));
    }

    @Test
    void arrayDecodesUserCompositeElementsWithNulls() {
        Codec<?> element = UserTypeCodecs.compositeCodec(
                99003, "pt_t", List.of("x", "y"), List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.INT4)));
        Codec<?> compositeArray = UserTypeCodecs.arrayCodec(99011, element);
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) decode(compositeArray, "{\"(1,2)\",NULL}");
        assertEquals(new PgComposite("pt_t", List.of(1, 2)), rows.get(0));
        assertNull(rows.get(1));
    }

    @Test
    void compositeEncodesFieldsViaFieldCodecs() {
        Codec<PgComposite> composite = UserTypeCodecs.compositeCodec(
                99003,
                "point_t",
                List.of("id", "name"),
                List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.TEXT)));
        assertEquals("(1,hello)", encode(composite, new PgComposite("point_t", List.of(1, "hello"))));
    }

    @Test
    void compositeEncodeQuotesAndRoundTrips() {
        Codec<PgComposite> composite = textPair(99004);
        // A comma, quote, backslash, whitespace, and the empty string all require quoting/escaping.
        String literal = encode(composite, new PgComposite("pair_t", List.of("x,y \"z\" \\w", "")));
        assertEquals("(\"x,y \"\"z\"\" \\\\w\",\"\")", literal);
        // The encoded literal decodes back to the original composite value.
        assertEquals(new PgComposite("pair_t", List.of("x,y \"z\" \\w", "")), decode(composite, literal));
    }

    @Test
    void compositeEncodesNullFieldAsEmptyToken() {
        Codec<PgComposite> composite = UserTypeCodecs.compositeCodec(
                99005, "opt_t", List.of("label", "n"), List.of(registry.forOid(Oids.TEXT), registry.forOid(Oids.INT4)));
        assertEquals("(,7)", encode(composite, new PgComposite("opt_t", Arrays.asList(null, 7))));
    }

    @Test
    void compositeEncodeRejectsWrongAttributeCount() {
        Codec<PgComposite> composite = textPair(99006);
        assertThrows(PgException.class, () -> encode(composite, new PgComposite("pair_t", List.of("only-one"))));
    }

    @Test
    void compositeHandlesQuotingAndNull() {
        Codec<?> composite = UserTypeCodecs.compositeCodec(
                99004, "pair_t", List.of("a", "b"), List.of(registry.forOid(Oids.TEXT), registry.forOid(Oids.TEXT)));
        PgComposite withComma = (PgComposite) decode(composite, "(\"a,b\",x)");
        assertEquals("a,b", withComma.attributes().get(0));
        assertEquals("x", withComma.attributes().get(1));

        PgComposite withNull = (PgComposite) decode(composite, "(,present)");
        assertNull(withNull.attributes().get(0));
        assertEquals("present", withNull.attributes().get(1));
    }

    @Test
    void arrayOfCompositesEncodesQuotedRecordLiterals() {
        Codec<PgComposite> element = textPair(99012);
        @SuppressWarnings("unchecked")
        Codec<Object> array = (Codec<Object>) UserTypeCodecs.arrayCodec(99013, element);
        // Each record literal contains structural characters, so the array quoting always wraps it;
        // a quote/backslash inside a field escapes at both the record and the array level.
        List<Object> value = Arrays.asList(
                new PgComposite("pair_t", List.of("plain", "a \"b\"")),
                null,
                new PgComposite("pair_t", Arrays.asList(null, "x,y")));
        String literal = new String(array.encodeText(value, context), StandardCharsets.UTF_8);
        assertEquals("{\"(plain,\\\"a \\\"\\\"b\\\"\\\"\\\")\",NULL,\"(,\\\"x,y\\\")\"}", literal);
        // The literal decodes back to the same composites (a NULL element stays null).
        assertEquals(value, decode(UserTypeCodecs.arrayCodec(99013, element), literal));
    }

    @Test
    void nestedCompositeEncodesAndDecodes() {
        // A composite field whose codec is itself a composite: encoding nests the record literal
        // (quoted at the outer level), and decoding yields a nested PgComposite.
        Codec<PgComposite> inner = UserTypeCodecs.compositeCodec(
                99007, "pt_t", List.of("x", "y"), List.of(registry.forOid(Oids.INT4), registry.forOid(Oids.INT4)));
        Codec<PgComposite> outer = UserTypeCodecs.compositeCodec(
                99008, "seg_t", List.of("label", "p"), List.of(registry.forOid(Oids.TEXT), inner));
        PgComposite value = new PgComposite("seg_t", List.of("s1", new PgComposite("pt_t", List.of(1, 2))));
        String literal = encode(outer, value);
        assertEquals("(s1,\"(1,2)\")", literal);
        assertEquals(value, decode(outer, literal));
        // A bare attribute List for the nested field (no type name) is accepted and encodes the same.
        assertEquals(literal, encode(outer, new PgComposite("seg_t", List.of("s1", List.of(1, 2)))));
    }
}
