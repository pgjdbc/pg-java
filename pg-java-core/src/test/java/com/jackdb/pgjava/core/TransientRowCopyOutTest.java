package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import com.jackdb.pgjava.core.codec.Codec;
import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.core.codec.Codecs;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import com.jackdb.pgjava.protocol.message.DataRow;
import org.junit.jupiter.api.Test;

/**
 * Guards the transient-row copy-out contract (ADR-0005): a value handed to the caller must be
 * independent of the shared, reused row payload so it survives the next {@code next()} overwriting
 * that buffer. {@code getString} (via {@code new String(byte[]...)}) and the numeric getters (which
 * box a primitive) copy by construction; the real risk surface is any getter or codec that returns a
 * {@code byte[]} view aliasing the payload. These pin that down with a buffer-mutation check.
 */
class TransientRowCopyOutTest {

    @Test
    void getBytesReturnsCopyIndependentOfThePayloadBuffer() {
        // A three-byte column framed by sentinel bytes, in a mutable payload we can overwrite.
        byte[] payload = {(byte) 0xFF, 1, 2, 3, (byte) 0xFF};
        SimpleRow row = new SimpleRow(null, null); // getBytes reads only the DataRow, no metadata/connection
        row.update(new DataRow(payload, new int[] {1}, new int[] {3}));

        byte[] retained = row.getBytes(1);
        assertArrayEquals(new byte[] {1, 2, 3}, retained);

        // Simulate the buffer being reused for the next row: overwrite the backing bytes in place.
        payload[1] = 42;
        payload[2] = 42;
        payload[3] = 42;

        // The already-returned value must be untouched -- proof it was copied out, not a view.
        assertArrayEquals(new byte[] {1, 2, 3}, retained);
    }

    @Test
    void getBytesReturnsADistinctArrayEachCall() {
        byte[] payload = {1, 2, 3};
        SimpleRow row = new SimpleRow(null, null);
        row.update(new DataRow(payload, new int[] {0}, new int[] {3}));
        assertNotSame(row.getBytes(1), row.getBytes(1), "each getBytes must hand out its own array");
    }

    @Test
    void byteaBinaryCodecDecodesIntoACopyNotASliceView() {
        // getObject(bytea) and get(i, byte[].class) route through this codec; it must not return an
        // array backed by the (transient) payload the ByteSlice views.
        Codec<?> bytea = Codecs.defaultRegistry().forOid(Oids.BYTEA);
        byte[] payload = {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF};
        Object decoded = bytea.decode(
                new ByteSlice(payload, 0, payload.length), ProtocolConstants.FORMAT_BINARY, CodecContext.defaults());

        byte[] bytes = (byte[]) decoded;
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, bytes);

        payload[0] = 0; // overwrite the source region
        assertArrayEquals(
                new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF},
                bytes,
                "the bytea codec must copy out of the slice, not alias it");
    }
}
