package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

/**
 * Guards the transient-row copy-out contract (ADR-0005): a value handed to the caller must be
 * independent of the shared, reused row payload so it survives the next {@code next()} overwriting
 * that buffer. {@code getString} (via {@code new String(byte[]...)}) and the numeric getters (which
 * box a primitive) copy by construction. The remaining risk surface is a {@code byte[]}: getBytes is
 * bytea-only and decodes through the codec (see {@link SimpleRowGetBytesTest}), so the copy-out that
 * matters here is the bytea codec's -- it must not alias the transient payload.
 */
class TransientRowCopyOutTest {

    @Test
    void byteaBinaryCodecDecodesIntoACopyNotASliceView() {
        // getObject(bytea), get(i, byte[].class) and getBytes route through this codec; it must not
        // return an array backed by the (transient) payload the ByteSlice views.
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
