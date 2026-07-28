package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The open-addressed OID table behind {@link CodecRegistry}. The interesting cases are the ones a
 * {@code HashMap} handles for free: growth, and removal from the middle of a probe cluster (the
 * registry removes a user type's OID after DDL, then re-adds it).
 */
class OidCodecTableTest {

    /** A distinguishable codec per OID; only identity matters here. */
    private static Codec<?> codec(int oid) {
        return new StubCodec(oid);
    }

    private record StubCodec(int id) implements Codec<Object> {
        @Override
        public int[] oids() {
            return new int[] {id};
        }

        @Override
        public Class<Object> javaType() {
            return Object.class;
        }

        @Override
        public Object decode(
                org.postgresql.client.protocol.buffer.ByteSlice slice, int formatCode, CodecContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] encodeText(Object value, CodecContext context) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void storesAndReplacesByOid() {
        OidCodecTable table = new OidCodecTable();
        Codec<?> first = codec(1);
        Codec<?> second = codec(2);

        assertNull(table.get(1043));
        assertFalse(table.containsKey(1043));

        table.put(1043, first);
        assertSame(first, table.get(1043));
        assertTrue(table.containsKey(1043));

        table.put(1043, second);
        assertSame(second, table.get(1043), "put replaces");

        table.putIfAbsent(1043, first);
        assertSame(second, table.get(1043), "putIfAbsent is first-wins");
    }

    @Test
    void oidZeroIsStorableEvenThoughItMarksAnEmptySlot() {
        // The compat layer binds an untyped PGobject array under the unspecified OID, so 0 has to
        // behave like any other key even though the table uses it to mark an empty slot.
        OidCodecTable table = new OidCodecTable();
        assertNull(table.get(0));
        assertFalse(table.containsKey(0));

        Codec<?> untyped = codec(1);
        table.put(0, untyped);
        assertSame(untyped, table.get(0));
        assertTrue(table.containsKey(0));

        // And it does not shadow, or get shadowed by, a real OID.
        Codec<?> varchar = codec(2);
        table.put(1043, varchar);
        assertSame(untyped, table.get(0));
        assertSame(varchar, table.get(1043));

        table.remove(0);
        assertNull(table.get(0));
        assertSame(varchar, table.get(1043));
    }

    @Test
    void survivesGrowthAndAgreesWithAMap() {
        // Well past the initial capacity, with OIDs both dense (built-in-like) and sparse
        // (user-type-like), so the table has to grow and rehash more than once.
        OidCodecTable table = new OidCodecTable();
        Map<Integer, Codec<?>> reference = new HashMap<>();
        for (int i = 1; i <= 400; i++) {
            put(table, reference, i);
            put(table, reference, 16384 + i * 37);
        }
        assertAgrees(table, reference);
    }

    @Test
    void removalKeepsTheRestOfTheProbeClusterReachable() {
        // Removing from the middle of a cluster must shift the entries behind it back, or the ones
        // that probed past the hole become unreachable. Drive it with a batch of OIDs, remove every
        // third, and check the survivors and the re-adds.
        OidCodecTable table = new OidCodecTable();
        Map<Integer, Codec<?>> reference = new HashMap<>();
        for (int i = 1; i <= 300; i++) {
            put(table, reference, 16384 + i);
        }
        for (int i = 1; i <= 300; i += 3) {
            table.remove(16384 + i);
            reference.remove(16384 + i);
        }
        assertAgrees(table, reference);

        for (int i = 1; i <= 300; i += 3) {
            put(table, reference, 16384 + i);
        }
        assertAgrees(table, reference);
    }

    @Test
    void removingAnAbsentOidChangesNothing() {
        OidCodecTable table = new OidCodecTable();
        Codec<?> present = codec(1);
        table.put(23, present);
        table.remove(1043);
        assertSame(present, table.get(23));
    }

    private static void put(OidCodecTable table, Map<Integer, Codec<?>> reference, int oid) {
        Codec<?> codec = codec(oid);
        table.put(oid, codec);
        reference.put(oid, codec);
    }

    private static void assertAgrees(OidCodecTable table, Map<Integer, Codec<?>> reference) {
        for (Map.Entry<Integer, Codec<?>> entry : reference.entrySet()) {
            assertSame(entry.getValue(), table.get(entry.getKey()), "oid " + entry.getKey());
        }
        // And nothing the reference dropped is still reachable.
        for (int oid = 1; oid <= 20_000; oid++) {
            if (!reference.containsKey(oid)) {
                assertNull(table.get(oid), "oid " + oid + " should be absent");
            }
        }
    }
}
