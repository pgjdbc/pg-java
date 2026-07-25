package org.postgresql.client.core.codec;

/**
 * Builds a {@link CodecRegistry} seeded with the built-in codecs (ADR-0011). Built-in type OIDs
 * are global, so every connection starts from the same set; user-defined type codecs are added
 * to a connection's own registry later.
 */
public final class Codecs {

    private Codecs() {}

    /** A registry with the built-in codecs and the text/raw fallback registered. */
    public static CodecRegistry defaultRegistry() {
        CodecRegistry registry = new CodecRegistry();
        registry.registerFallback(new RawTextCodec());
        ScalarCodecs.register(registry);
        TemporalCodecs.register(registry);
        MiscCodecs.register(registry);
        RangeCodecs.register(registry);
        ArrayCodecs.register(registry);
        return registry;
    }
}
