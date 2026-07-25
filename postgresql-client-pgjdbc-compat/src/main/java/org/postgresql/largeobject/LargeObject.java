package org.postgresql.largeobject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.SQLException;
import java.util.Arrays;
import org.postgresql.client.compat.internal.PSQLExceptions;
import org.postgresql.client.core.PgLargeObject;

/**
 * pgjdbc-compatible handle to an open large object (N4.3), wrapping the core {@link PgLargeObject}.
 * Valid only within the transaction that opened it; {@link #close()} releases the descriptor.
 */
public class LargeObject implements AutoCloseable {

    /** Seek relative to the start of the object. */
    public static final int SEEK_SET = 0;

    /** Seek relative to the current position. */
    public static final int SEEK_CUR = 1;

    /** Seek relative to the end of the object. */
    public static final int SEEK_END = 2;

    /** Chunk size for the stream views; matches pgjdbc's default blob buffer. */
    private static final int DEFAULT_STREAM_BUFFER = 4096;

    private final PgLargeObject lo;
    private final long oid;

    LargeObject(PgLargeObject lo, long oid) {
        this.lo = lo;
        this.oid = oid;
    }

    /** The OID of this large object. */
    public long getLongOID() {
        return oid;
    }

    /** Reads up to {@code len} bytes from the current position. */
    public byte[] read(int len) throws SQLException {
        return PSQLExceptions.call(() -> lo.read(len));
    }

    /** Reads up to {@code len} bytes into {@code buf} at {@code off}; returns the count read. */
    public int read(byte[] buf, int off, int len) throws SQLException {
        byte[] data = read(len);
        System.arraycopy(data, 0, buf, off, data.length);
        return data.length;
    }

    /** Writes all of {@code buf} at the current position. */
    public void write(byte[] buf) throws SQLException {
        PSQLExceptions.run(() -> lo.write(buf));
    }

    /** Writes {@code len} bytes of {@code buf} starting at {@code off}. */
    public void write(byte[] buf, int off, int len) throws SQLException {
        write(Arrays.copyOfRange(buf, off, off + len));
    }

    /** Seeks to {@code pos} relative to {@code ref} ({@link #SEEK_SET}/{@link #SEEK_CUR}/{@link #SEEK_END}). */
    public void seek(int pos, int ref) throws SQLException {
        PSQLExceptions.run(() -> lo.seek(pos, ref));
    }

    /** Seeks to absolute position {@code pos}. */
    public void seek(int pos) throws SQLException {
        seek(pos, SEEK_SET);
    }

    /** The current read/write position. */
    public int tell() throws SQLException {
        return PSQLExceptions.call(lo::tell);
    }

    /** Seeks to {@code pos} relative to {@code ref} via {@code lo_lseek64}, exact past 2 GB. */
    public void seek64(long pos, int ref) throws SQLException {
        PSQLExceptions.run(() -> lo.seek64(pos, ref));
    }

    /** The current read/write position via {@code lo_tell64}, exact past 2 GB. */
    public long tell64() throws SQLException {
        return PSQLExceptions.call(lo::tell64);
    }

    /**
     * The size of the object in bytes (seeks to the end and restores the position). Overflows past
     * 2 GB; use {@link #size64()} there.
     */
    public int size() throws SQLException {
        int current = tell();
        seek(0, SEEK_END);
        int length = tell();
        seek(current, SEEK_SET);
        return length;
    }

    /** The size of the object in bytes as a long, exact past 2 GB. */
    public long size64() throws SQLException {
        long current = tell64();
        seek64(0, SEEK_END);
        long length = tell64();
        seek64(current, SEEK_SET);
        return length;
    }

    /** Truncates (or zero-extends) the object to {@code len} bytes. */
    public void truncate(int len) throws SQLException {
        PSQLExceptions.run(() -> lo.truncate(len));
    }

    /** Truncates (or zero-extends) the object to {@code len} bytes, exact past 2 GB. */
    public void truncate64(long len) throws SQLException {
        PSQLExceptions.run(() -> lo.truncate64(len));
    }

    /** An {@link InputStream} over the object from its current position to its end. */
    public InputStream getInputStream() throws SQLException {
        return getInputStream(DEFAULT_STREAM_BUFFER, -1);
    }

    /** An {@link InputStream} that yields at most {@code limit} bytes. */
    public InputStream getInputStream(long limit) throws SQLException {
        return getInputStream(DEFAULT_STREAM_BUFFER, limit);
    }

    /** An {@link InputStream} reading {@code bufferSize}-byte chunks, capped at {@code limit} ({@code -1} for no cap). */
    public InputStream getInputStream(int bufferSize, long limit) throws SQLException {
        int chunk = Math.max(1, bufferSize);
        long start = tell64();
        return new InputStream() {
            private byte[] buffer = new byte[0];
            private int pos;
            private long remaining = limit < 0 ? Long.MAX_VALUE : limit;
            // The large-object position at the END of `buffer`; the stream's logical position is this minus
            // the bytes buffered but not yet consumed. mark/reset seek the object, so they are supported.
            private long objectPos = start;
            private long markObjectPos = -1;
            private long markRemaining;

            private long logicalPos() {
                return objectPos - (buffer.length - pos);
            }

            @Override
            public int read() throws IOException {
                if (!fill()) {
                    return -1;
                }
                remaining--;
                return buffer[pos++] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) {
                    return 0;
                }
                if (!fill()) {
                    return -1;
                }
                int n = (int) Math.min(Math.min(len, buffer.length - pos), remaining);
                System.arraycopy(buffer, pos, b, off, n);
                pos += n;
                remaining -= n;
                return n;
            }

            @Override
            public boolean markSupported() {
                return true;
            }

            @Override
            public void mark(int readlimit) {
                markObjectPos = logicalPos();
                markRemaining = remaining;
            }

            @Override
            public void reset() throws IOException {
                if (markObjectPos < 0) {
                    throw new IOException("reset without a preceding mark");
                }
                seekTo(markObjectPos);
                remaining = markRemaining;
            }

            @Override
            public long skip(long n) throws IOException {
                if (n <= 0) {
                    return 0;
                }
                long current = logicalPos();
                long objectSize;
                try {
                    objectSize = LargeObject.this.size64();
                } catch (SQLException e) {
                    throw new IOException(e);
                }
                long available = Math.min(remaining, objectSize - current);
                long skipped = Math.min(n, Math.max(0, available));
                seekTo(current + skipped);
                remaining -= skipped;
                return skipped;
            }

            /** Seeks the object to {@code target} and drops the read-ahead buffer. */
            private void seekTo(long target) throws IOException {
                try {
                    LargeObject.this.seek64(target, SEEK_SET);
                } catch (SQLException e) {
                    throw new IOException(e);
                }
                buffer = new byte[0];
                pos = 0;
                objectPos = target;
            }

            /** Ensures the buffer has unread data; false at end-of-object or once the cap is hit. */
            private boolean fill() throws IOException {
                if (remaining <= 0) {
                    return false;
                }
                if (pos < buffer.length) {
                    return true;
                }
                try {
                    buffer = LargeObject.this.read(chunk);
                } catch (SQLException e) {
                    throw new IOException(e);
                }
                objectPos += buffer.length;
                pos = 0;
                return buffer.length > 0;
            }
        };
    }

    /** An {@link OutputStream} writing to the object at its current position; buffered, flushed on close. */
    public OutputStream getOutputStream() throws SQLException {
        return new OutputStream() {
            private final byte[] buffer = new byte[DEFAULT_STREAM_BUFFER];
            private int count;

            @Override
            public void write(int b) throws IOException {
                if (count == buffer.length) {
                    flush();
                }
                buffer[count++] = (byte) b;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                flush();
                try {
                    LargeObject.this.write(b, off, len);
                } catch (SQLException e) {
                    throw new IOException(e);
                }
            }

            @Override
            public void flush() throws IOException {
                if (count > 0) {
                    try {
                        LargeObject.this.write(buffer, 0, count);
                    } catch (SQLException e) {
                        throw new IOException(e);
                    }
                    count = 0;
                }
            }

            @Override
            public void close() throws IOException {
                flush();
            }
        };
    }

    @Override
    public void close() throws SQLException {
        PSQLExceptions.run(lo::close);
    }
}
