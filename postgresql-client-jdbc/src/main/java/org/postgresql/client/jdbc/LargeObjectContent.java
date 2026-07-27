package org.postgresql.client.jdbc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.SQLException;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgLargeObject;

/**
 * The bytes of a large object, addressed by OID, for the {@code Blob}/{@code Clob} implementations
 * over an {@code oid} column (C23.16). PostgreSQL has no BLOB type: a value too large for a row is
 * stored in {@code pg_largeobject} and the column holds its OID, which is the shape pgjdbc's
 * {@code Blob} has always had and the shape ported applications store.
 *
 * <p>Each operation opens the object, does its work, and closes it. A large object handle is only
 * valid inside the transaction that opened it, so holding one across calls would make a {@code Blob}
 * silently expire at the next commit; reopening per call costs a round trip and always works. The
 * transaction requirement itself remains the caller's: {@code lo_open} outside one fails on the
 * server, which is why applications using large objects run with autocommit off.
 */
final class LargeObjectContent {

    /** {@code INV_READ}, the {@code lo_open} mode flag. */
    private static final int READ = 0x00040000;

    /** {@code INV_READ | INV_WRITE}. */
    private static final int READ_WRITE = 0x00060000;

    /** {@code SEEK_SET} / {@code SEEK_END} for {@code lo_lseek64}. */
    private static final int SEEK_SET = 0;

    private static final int SEEK_END = 2;

    /** How much a stream reads per {@code lo_read}; large objects are read in chunks, not whole. */
    private static final int CHUNK = 8192;

    private final PgConnection core;
    private final long oid;

    LargeObjectContent(PgConnection core, long oid) {
        this.core = core;
        this.oid = oid;
    }

    long oid() {
        return oid;
    }

    /** The object's size in bytes, found by seeking to its end. */
    long length() throws SQLException {
        return call(lo -> lo.seek64(0, SEEK_END));
    }

    /** Reads up to {@code length} bytes from the 1-based {@code position}. */
    byte[] getBytes(long position, int length) throws SQLException {
        return call(lo -> {
            lo.seek64(position - 1, SEEK_SET);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(length, CHUNK));
            while (out.size() < length) {
                byte[] chunk = lo.read(Math.min(CHUNK, length - out.size()));
                if (chunk.length == 0) {
                    break; // end of object
                }
                out.write(chunk, 0, chunk.length);
            }
            return out.toByteArray();
        });
    }

    /** Writes {@code bytes} at the 1-based {@code position}, returning how many were written. */
    int setBytes(long position, byte[] bytes, int offset, int length) throws SQLException {
        byte[] slice = offset == 0 && length == bytes.length
                ? bytes
                : java.util.Arrays.copyOfRange(bytes, offset, offset + length);
        return call(lo -> {
            lo.seek64(position - 1, SEEK_SET);
            return lo.write(slice);
        });
    }

    void truncate(long length) throws SQLException {
        call(lo -> {
            lo.truncate64(length);
            return null;
        });
    }

    /**
     * A stream over the object's bytes from the 1-based {@code position}. The object is reopened for
     * each chunk, for the reason the class doc gives: a handle held across the caller's commit would
     * be dead, and a stream is exactly the thing a caller holds for a while.
     */
    InputStream inputStream(long position, long length) {
        return new InputStream() {
            private long next = position;
            private long remaining = length;
            private byte[] buffer = new byte[0];
            private int offset;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] out, int off, int len) throws IOException {
                if (offset == buffer.length && !fill()) {
                    return -1;
                }
                int n = Math.min(len, buffer.length - offset);
                System.arraycopy(buffer, offset, out, off, n);
                offset += n;
                return n;
            }

            private boolean fill() throws IOException {
                if (remaining <= 0) {
                    return false;
                }
                try {
                    buffer = getBytes(next, (int) Math.min(CHUNK, remaining));
                } catch (SQLException e) {
                    throw new IOException("failed to read large object " + oid, e);
                }
                offset = 0;
                next += buffer.length;
                remaining -= buffer.length;
                return buffer.length > 0;
            }
        };
    }

    /** A stream that appends to the object from the 1-based {@code position}. */
    OutputStream outputStream(long position) {
        return new OutputStream() {
            private long next = position;

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] bytes, int off, int len) throws IOException {
                try {
                    next += setBytes(next, bytes, off, len);
                } catch (SQLException e) {
                    throw new IOException("failed to write large object " + oid, e);
                }
            }
        };
    }

    /** Whether {@code pattern} occurs at or after the 1-based {@code start}, else -1. */
    long position(byte[] pattern, long start) throws SQLException {
        if (pattern.length == 0) {
            return start;
        }
        long size = length();
        for (long at = start; at + pattern.length - 1 <= size; at++) {
            if (java.util.Arrays.equals(getBytes(at, pattern.length), pattern)) {
                return at;
            }
        }
        return -1;
    }

    private interface Action<T> {
        T run(PgLargeObject lo) throws SQLException;
    }

    /**
     * Opens the object, runs {@code action}, and closes it. Opened read-write because a caller that
     * has a {@code Blob} may write through it; a read-only transaction or insufficient privileges
     * surface as the server's own error.
     */
    private <T> T call(Action<T> action) throws SQLException {
        try (PgLargeObject lo = core.openLargeObject(oid, READ_WRITE)) {
            return action.run(lo);
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /** Reads the whole object, for the callers that need it materialized. */
    byte[] readAll() throws SQLException {
        long size = length();
        if (size > Integer.MAX_VALUE) {
            throw new SQLException("large object " + oid + " is " + size + " bytes, too large to materialize");
        }
        return getBytes(1, (int) size);
    }

    /** Read-only open mode, for callers that must not imply write access. */
    static int readMode() {
        return READ;
    }
}
