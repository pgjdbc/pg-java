package org.postgresql.client.core.codec;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;

/**
 * Resolves a {@link Codec} by PostgreSQL type OID or by Java type (ADR-0011).
 *
 * <p>Built-in type OIDs are stable and global, so a registry is seeded from the shared
 * built-in set; an instance is per connection so user-defined type OIDs (resolved per database)
 * can be added without leaking into other connections. An OID with no registered codec resolves
 * to the text/raw fallback, so every value is at least accessible (set in C10.2).
 */
@Experimental
public final class CodecRegistry {

    /** Creates an empty instance; Codecs.defaultRegistry() builds one, and callers may build their own. */
    public CodecRegistry() {}

    // int-keyed: a HashMap<Integer, ...> allocates a box per lookup for any OID above the
    // Integer cache, and a column read resolves its codec by OID on every row.
    private final OidCodecTable byOid = new OidCodecTable();
    private final Map<Class<?>, Codec<?>> byType = new HashMap<>();
    private final Map<Class<?>, Codec<?>> rangeByElementType = new HashMap<>();
    private final Map<Class<?>, Codec<?>> multirangeByElementType = new HashMap<>();
    private final Map<Class<?>, Codec<?>> arrayByElementType = new HashMap<>();
    private @Nullable Codec<?> fallback;

    /** Registers a codec for all of its OIDs and (as the first wins) its Java type. */
    public void register(Codec<?> codec) {
        for (int oid : codec.oids()) {
            byOid.putIfAbsent(oid, codec);
        }
        byType.putIfAbsent(codec.javaType(), codec);
    }

    /**
     * Registers a codec for all of its OIDs and its Java type, <em>replacing</em> any existing mapping
     * (unlike {@link #register}, which is first-wins). The pgjdbc compatibility layer uses this to map
     * built-in types (interval, geometric, money, ...) onto their {@code org.postgresql.*} representations
     * over the built-in codecs, at connect time before any query runs.
     */
    public void registerOverriding(Codec<?> codec) {
        for (int oid : codec.oids()) {
            byOid.put(oid, codec);
        }
        byType.put(codec.javaType(), codec);
    }

    /** Sets the codec used for any OID without a specific codec (the text/raw fallback). */
    public void registerFallback(Codec<?> fallback) {
        this.fallback = fallback;
    }

    /** The codec for an OID, or the fallback when none is registered (may be null before C10.2). */
    public @Nullable Codec<?> forOid(int oid) {
        Codec<?> codec = byOid.get(oid);
        return codec != null ? codec : fallback;
    }

    /** Whether a specific (non-fallback) codec is registered for {@code oid}. */
    public boolean hasOid(int oid) {
        return byOid.containsKey(oid);
    }

    /**
     * Removes the codec registered for {@code oid}, so the OID falls back again. Used to invalidate
     * a cached user-defined type after DDL (C10.9); the by-Java-type mapping is left untouched.
     */
    public void remove(int oid) {
        byOid.remove(oid);
    }

    /** The codec registered for a Java type, or {@code null} if none. */
    @SuppressWarnings("unchecked")
    public <T> @Nullable Codec<T> forType(Class<T> type) {
        return (Codec<T>) byType.get(type);
    }

    /**
     * Associates a range and multirange codec with the Java type of their element (subtype). A
     * bound {@code PgRange}/{@code PgMultirange} erases its element type, so the parameter encoder
     * resolves the right range OID from a bound value's runtime class through these maps (first
     * registration wins, matching {@link #register}).
     */
    public void registerRangeForElement(Class<?> elementType, Codec<?> rangeCodec, Codec<?> multirangeCodec) {
        rangeByElementType.putIfAbsent(elementType, rangeCodec);
        multirangeByElementType.putIfAbsent(elementType, multirangeCodec);
    }

    /** The range codec whose element (subtype) Java type is {@code elementType}, or {@code null}. */
    public @Nullable Codec<?> rangeForElementType(Class<?> elementType) {
        return rangeByElementType.get(elementType);
    }

    /** The multirange codec whose element (subtype) Java type is {@code elementType}, or {@code null}. */
    public @Nullable Codec<?> multirangeForElementType(Class<?> elementType) {
        return multirangeByElementType.get(elementType);
    }

    /**
     * Registers {@code arrayCodec} as the canonical array codec for a bound {@code List} whose
     * elements have Java type {@code elementType}. Several PostgreSQL array types can share one Java
     * element type (for example text/varchar/bpchar/name/json all decode to {@code String}); only
     * the canonical one is registered here, so a bound {@code List<String>} resolves to {@code text[]}.
     */
    public void registerArrayForElement(Class<?> elementType, Codec<?> arrayCodec) {
        arrayByElementType.putIfAbsent(elementType, arrayCodec);
    }

    /** The canonical array codec whose element Java type is {@code elementType}, or {@code null}. */
    public @Nullable Codec<?> arrayForElementType(Class<?> elementType) {
        return arrayByElementType.get(elementType);
    }

    /** The text/raw fallback codec. */
    public @Nullable Codec<?> fallback() {
        return fallback;
    }
}
