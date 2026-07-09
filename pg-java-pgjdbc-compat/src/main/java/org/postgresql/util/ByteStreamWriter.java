package org.postgresql.util;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * pgjdbc-compatible {@code org.postgresql.util.ByteStreamWriter} (N4.3): a producer of a
 * known-length byte stream, used to feed COPY data without materializing it first.
 */
public interface ByteStreamWriter {

    /** The exact number of bytes {@link #writeTo(ByteStreamTarget)} will produce. */
    int getLength();

    /** Writes the bytes to {@code target}'s stream. */
    void writeTo(ByteStreamTarget target) throws IOException;

    /** A writer over the remaining bytes of one or more {@link ByteBuffer}s. */
    static ByteStreamWriter of(ByteBuffer... buf) {
        return buf.length == 1 ? new ByteBufferByteStreamWriter(buf[0]) : new ByteBuffersByteStreamWriter(buf);
    }

    /** The destination a {@link ByteStreamWriter} writes into. */
    interface ByteStreamTarget {

        /** The stream to write the bytes to. */
        OutputStream getOutputStream();
    }
}
