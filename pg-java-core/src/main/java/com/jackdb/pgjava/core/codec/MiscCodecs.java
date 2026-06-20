package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.protocol.Oids;
import java.util.UUID;

/**
 * Built-in codecs for uuid, json/jsonb, and the network address types (ADR-0011).
 *
 * <p>uuid decodes to {@link java.util.UUID}. json and jsonb are exposed as their raw text by
 * default (a JSON-binding side module is an open question, not core), and inet/cidr/macaddr/
 * macaddr8 are exposed as text for now; richer network types are post-MVP.
 */
final class MiscCodecs {

    private MiscCodecs() {}

    static void register(CodecRegistry registry) {
        registry.register(new UuidCodec());
        registry.register(new StringPassthroughCodec(Oids.JSON, Oids.JSONB));
        registry.register(new StringPassthroughCodec(Oids.INET, Oids.CIDR, Oids.MACADDR, Oids.MACADDR8));
    }

    static final class UuidCodec extends AbstractCodec<UUID> {
        UuidCodec() {
            super(UUID.class, Oids.UUID);
        }

        @Override
        protected UUID decodeText(String text, CodecContext context) {
            return UUID.fromString(text);
        }
    }

    /** Exposes a type's value as its raw server text (json/jsonb, network addresses). */
    static final class StringPassthroughCodec extends AbstractCodec<String> {
        StringPassthroughCodec(int... oids) {
            super(String.class, oids);
        }

        @Override
        protected String decodeText(String text, CodecContext context) {
            return text;
        }
    }
}
