package org.postgresql.util;

import java.io.IOException;
import java.nio.ByteBuffer;

/** The multi-buffer form behind {@link ByteStreamWriter#of(ByteBuffer...)}. */
class ByteBuffersByteStreamWriter implements ByteStreamWriter {

    private final ByteBuffer[] buffers;
    private final int length;

    ByteBuffersByteStreamWriter(ByteBuffer... buffers) {
        this.buffers = buffers;
        int total = 0;
        for (ByteBuffer b : buffers) {
            total += b.remaining();
        }
        this.length = total;
    }

    @Override
    public int getLength() {
        return length;
    }

    @Override
    public void writeTo(ByteStreamTarget target) throws IOException {
        for (ByteBuffer b : buffers) {
            new ByteBufferByteStreamWriter(b).writeTo(target);
        }
    }
}
