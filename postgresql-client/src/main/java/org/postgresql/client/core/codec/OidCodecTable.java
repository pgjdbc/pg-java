package org.postgresql.client.core.codec;

import org.jspecify.annotations.Nullable;

/**
 * An OID-keyed codec table: open-addressed, linear-probing, with {@code int} keys.
 *
 * <p>{@code HashMap<Integer, Codec<?>>} boxes the OID on every lookup, and the box escapes into
 * {@code HashMap.get}, so it is a real 16-byte allocation for any OID outside the
 * {@code Integer.valueOf} cache -- which is every OID above 127, including varchar, timestamp and
 * numeric. A column read resolves its codec by OID, so that allocation is per column per row.
 *
 * <p>OID 0 is {@code InvalidOid}, so it serves as the empty-slot sentinel; its own entry lives in
 * a field beside the table, because a codec may legitimately claim it -- the compat layer binds an
 * untyped {@code PGobject} array under the unspecified OID and lets the server's cast decide.
 * Removal shifts the following cluster back rather than leaving a tombstone, so a registry that
 * invalidates and re-adds a user type after DDL does not degrade.
 *
 * <p>Not thread-safe: a registry belongs to one connection (ADR-0005, ADR-0011).
 */
final class OidCodecTable {

    private static final int INITIAL_CAPACITY = 256; // power of two, comfortably over the built-ins

    private int[] keys;
    private @Nullable Codec<?>[] values;
    private int size;
    /** The entry for OID 0, which the table itself cannot hold: 0 is its empty-slot marker. */
    private @Nullable Codec<?> zeroOidCodec;

    OidCodecTable() {
        keys = new int[INITIAL_CAPACITY];
        values = new Codec<?>[INITIAL_CAPACITY];
    }

    /** The slot holding {@code oid}, or the empty slot where it belongs. */
    private int slotOf(int[] table, int oid) {
        int mask = table.length - 1;
        // OIDs are allocated sequentially, so the low bits are already well distributed; mix anyway
        // so a table sized near a run of consecutive OIDs does not cluster.
        int i = (oid * 0x9E3779B1) >>> 16 & mask;
        while (table[i] != 0 && table[i] != oid) {
            i = (i + 1) & mask;
        }
        return i;
    }

    @Nullable
    Codec<?> get(int oid) {
        if (oid == 0) {
            return zeroOidCodec;
        }
        int i = slotOf(keys, oid);
        return keys[i] == oid ? values[i] : null;
    }

    boolean containsKey(int oid) {
        return get(oid) != null;
    }

    /** Stores {@code codec} under {@code oid}, replacing any existing entry. */
    void put(int oid, Codec<?> codec) {
        if (oid == 0) {
            zeroOidCodec = codec;
            return;
        }
        int i = slotOf(keys, oid);
        if (keys[i] == oid) {
            values[i] = codec;
            return;
        }
        keys[i] = oid;
        values[i] = codec;
        size++;
        // Keep the load factor under 1/2: linear probing degrades sharply past that.
        if (size * 2 > keys.length) {
            grow();
        }
    }

    /** Stores {@code codec} only if {@code oid} has no entry yet (first registration wins). */
    void putIfAbsent(int oid, Codec<?> codec) {
        if (get(oid) == null) {
            put(oid, codec);
        }
    }

    /** Removes {@code oid}'s entry, shifting the probe cluster behind it back into the gap. */
    void remove(int oid) {
        if (oid == 0) {
            zeroOidCodec = null;
            return;
        }
        int i = slotOf(keys, oid);
        if (keys[i] != oid) {
            return;
        }
        keys[i] = 0;
        values[i] = null;
        size--;
        int mask = keys.length - 1;
        int j = (i + 1) & mask;
        while (keys[j] != 0) {
            int key = keys[j];
            Codec<?> value = values[j];
            keys[j] = 0;
            values[j] = null;
            size--;
            put(key, value);
            j = (j + 1) & mask;
        }
    }

    private void grow() {
        int[] oldKeys = keys;
        Codec<?>[] oldValues = values;
        keys = new int[oldKeys.length * 2];
        values = new Codec<?>[oldKeys.length * 2];
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != 0) {
                put(oldKeys[i], oldValues[i]);
            }
        }
    }
}
