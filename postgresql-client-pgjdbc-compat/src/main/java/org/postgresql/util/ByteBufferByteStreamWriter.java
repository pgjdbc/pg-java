package org.postgresql.util;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * pgjdbc-compatible {@link ByteStreamWriter} over the remaining bytes of a single
 * {@link ByteBuffer} (N4.3).
 */
public class ByteBufferByteStreamWriter implements ByteStreamWriter {

    private final ByteBuffer buf;
    private final int length;

    public ByteBufferByteStreamWriter(ByteBuffer buf) {
        this.buf = buf;
        this.length = buf.remaining();
    }

    @Override
    public int getLength() {
        return length;
    }

    @Override
    public void writeTo(ByteStreamTarget target) throws IOException {
        if (buf.hasArray()) {
            target.getOutputStream().write(buf.array(), buf.arrayOffset() + buf.position(), buf.remaining());
            return;
        }
        byte[] bytes = new byte[buf.remaining()];
        buf.duplicate().get(bytes);
        target.getOutputStream().write(bytes);
    }
}
