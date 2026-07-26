package org.postgresql.client.core;

/**
 * An open large object (Phase 19), backed by a server-side file descriptor obtained from
 * {@code lo_open}. Read/write/seek operate via the legacy fastpath; the object is valid only
 * within the transaction that opened it and must be {@link #close() closed}.
 */
public final class PgLargeObject implements AutoCloseable {

    private final CoreConnection connection;
    private final int fd;
    private boolean closed;

    PgLargeObject(CoreConnection connection, int fd) {
        this.connection = connection;
        this.fd = fd;
    }

    /** Reads up to {@code length} bytes from the current position. */
    public byte[] read(int length) {
        requireOpen();
        byte[] result = connection.fastpathCall(
                LargeObjects.LO_READ, new byte[][] {LargeObjects.int4(fd), LargeObjects.int4(length)});
        return result != null ? result : new byte[0];
    }

    /** Writes {@code data} at the current position and returns the number of bytes written. */
    public int write(byte[] data) {
        requireOpen();
        return LargeObjects.toInt4(LargeObjects.required(
                connection.fastpathCall(LargeObjects.LO_WRITE, new byte[][] {LargeObjects.int4(fd), data}),
                "lo_write"));
    }

    /** Seeks to {@code offset} relative to {@code whence} ({@code SEEK_SET}/{@code CUR}/{@code END}). */
    public int seek(int offset, int whence) {
        requireOpen();
        return LargeObjects.toInt4(LargeObjects.required(
                connection.fastpathCall(
                        LargeObjects.LO_LSEEK,
                        new byte[][] {LargeObjects.int4(fd), LargeObjects.int4(offset), LargeObjects.int4(whence)}),
                "lo_lseek"));
    }

    /** The current read/write position. */
    public int tell() {
        requireOpen();
        return LargeObjects.toInt4(LargeObjects.required(
                connection.fastpathCall(LargeObjects.LO_TELL, new byte[][] {LargeObjects.int4(fd)}), "lo_tell"));
    }

    /**
     * Seeks to {@code offset} relative to {@code whence} via {@code lo_lseek64} and returns the new
     * position. Required for objects past 2 GB, where the int-based {@link #seek(int, int)} and
     * {@link #tell()} overflow.
     *
     * <p>Pre-9.3 servers have no {@code lo_lseek64}; there this falls back to {@code lo_lseek},
     * which only reaches offsets that fit in an int.
     */
    public long seek64(long offset, int whence) {
        requireOpen();
        if (!supports64()) {
            return seekLegacy(offset, whence);
        }
        return LargeObjects.toInt8(LargeObjects.required(
                connection.fastpathCall(
                        LargeObjects.LO_LSEEK64,
                        new byte[][] {LargeObjects.int4(fd), LargeObjects.int8(offset), LargeObjects.int4(whence)}),
                "lo_lseek64"));
    }

    /**
     * The current read/write position via {@code lo_tell64}, exact past 2 GB. Pre-9.3 servers fall
     * back to {@code lo_tell}, which cannot report positions past 2 GB.
     */
    public long tell64() {
        requireOpen();
        if (!supports64()) {
            return tell();
        }
        return LargeObjects.toInt8(LargeObjects.required(
                connection.fastpathCall(LargeObjects.LO_TELL64, new byte[][] {LargeObjects.int4(fd)}), "lo_tell64"));
    }

    /** Truncates (or zero-extends) the object to {@code length} bytes. */
    public void truncate(int length) {
        requireOpen();
        connection.fastpathCall(
                LargeObjects.LO_TRUNCATE, new byte[][] {LargeObjects.int4(fd), LargeObjects.int4(length)});
    }

    /**
     * Truncates (or zero-extends) the object to {@code length} bytes via {@code lo_truncate64}.
     * Pre-9.3 servers fall back to {@code lo_truncate}, which only accepts int-sized lengths.
     */
    public void truncate64(long length) {
        requireOpen();
        if (!supports64()) {
            truncate(requireInt(length, "lo_truncate64"));
            return;
        }
        connection.fastpathCall(
                LargeObjects.LO_TRUNCATE64, new byte[][] {LargeObjects.int4(fd), LargeObjects.int8(length)});
    }

    /** Whether the server has the 64-bit fastpath functions (PG9.3+, ADR-0004). */
    private boolean supports64() {
        return connection.capabilities().supportsLargeObject64();
    }

    /** The pre-9.3 {@code lo_lseek} fallback: in-range offsets only, widened to a long. */
    private long seekLegacy(long offset, int whence) {
        return seek(requireInt(offset, "lo_lseek64"), whence);
    }

    private int requireInt(long value, String function) {
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new PgException(function + " requires PostgreSQL 9.3 or later; this server ("
                    + connection.capabilities().serverVersion().major() + "."
                    + connection.capabilities().serverVersion().minor()
                    + ") cannot address large-object offsets past 2 GB");
        }
        return (int) value;
    }

    private void requireOpen() {
        if (closed) {
            throw new PgException("large object is closed");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        connection.fastpathCall(LargeObjects.LO_CLOSE, new byte[][] {LargeObjects.int4(fd)});
    }
}
