package org.postgresql.client.jdbc;

import java.io.InputStream;
import java.io.OutputStream;
import java.sql.Blob;
import java.sql.SQLException;

/**
 * A {@link Blob} over a large object, for an {@code oid} column (C23.16). PostgreSQL has no BLOB
 * type; a value stored out of line lives in {@code pg_largeobject} and the column holds its OID.
 * That is the shape pgjdbc's {@code Blob} has always had, so it is the shape ported data is in.
 *
 * <p>{@link PgBlob} remains the {@code bytea} form. Which one a column yields is decided by its
 * type, not by configuration, so neither kind of application has to know about the other.
 *
 * <p>Nothing is read until asked for. A large object can be gigabytes, and the whole point of
 * storing one is not to have it in memory.
 */
final class LargeObjectBlob implements Blob {

    private final LargeObjectContent content;
    private boolean freed;

    LargeObjectBlob(LargeObjectContent content) {
        this.content = content;
    }

    /** The OID this blob refers to, which is what binding it as a parameter writes. */
    long oid() {
        return content.oid();
    }

    @Override
    public long length() throws SQLException {
        requireUsable();
        return content.length();
    }

    @Override
    public byte[] getBytes(long pos, int length) throws SQLException {
        requireUsable();
        requirePosition(pos);
        if (length < 0) {
            throw new SQLException("length must not be negative: " + length);
        }
        return content.getBytes(pos, length);
    }

    @Override
    public InputStream getBinaryStream() throws SQLException {
        requireUsable();
        return content.inputStream(1, Long.MAX_VALUE);
    }

    @Override
    public InputStream getBinaryStream(long pos, long length) throws SQLException {
        requireUsable();
        requirePosition(pos);
        return content.inputStream(pos, length);
    }

    @Override
    public long position(byte[] pattern, long start) throws SQLException {
        requireUsable();
        requirePosition(start);
        return content.position(pattern, start);
    }

    @Override
    public long position(Blob pattern, long start) throws SQLException {
        return position(pattern.getBytes(1, (int) pattern.length()), start);
    }

    @Override
    public int setBytes(long pos, byte[] bytes) throws SQLException {
        return setBytes(pos, bytes, 0, bytes.length);
    }

    @Override
    public int setBytes(long pos, byte[] bytes, int offset, int len) throws SQLException {
        requireUsable();
        requirePosition(pos);
        if (offset < 0 || len < 0 || offset + len > bytes.length) {
            throw new SQLException("offset/len out of range for a " + bytes.length + "-byte array");
        }
        return content.setBytes(pos, bytes, offset, len);
    }

    @Override
    public OutputStream setBinaryStream(long pos) throws SQLException {
        requireUsable();
        requirePosition(pos);
        return content.outputStream(pos);
    }

    @Override
    public void truncate(long len) throws SQLException {
        requireUsable();
        if (len < 0) {
            throw new SQLException("truncate length must not be negative: " + len);
        }
        content.truncate(len);
    }

    /**
     * Releases the handle. The large object itself is untouched: {@code free} ends this Java
     * object's access to it, and deleting it is {@code lo_unlink}'s job.
     */
    @Override
    public void free() {
        freed = true;
    }

    private void requireUsable() throws SQLException {
        if (freed) {
            throw new SQLException("this Blob has been freed");
        }
    }

    private static void requirePosition(long pos) throws SQLException {
        if (pos < 1) {
            throw new SQLException("position must be 1 or greater, got " + pos);
        }
    }
}
