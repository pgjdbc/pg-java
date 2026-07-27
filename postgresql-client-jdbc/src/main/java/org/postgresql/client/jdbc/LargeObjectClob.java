package org.postgresql.client.jdbc;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.nio.charset.Charset;
import java.sql.Clob;
import java.sql.NClob;
import java.sql.SQLException;

/**
 * A {@link Clob}/{@link NClob} over a large object, for an {@code oid} column (C23.16), the
 * character counterpart of {@link LargeObjectBlob}. {@link PgClob} remains the {@code text} form.
 *
 * <p>Character positions are byte positions here. A large object is a byte store with no character
 * index, so addressing one by character would mean decoding from the start on every call. pgjdbc
 * makes the same trade. For a single-byte encoding the two coincide; for a multi-byte one, a caller
 * that seeks into the middle of a character gets what it asked for, which is bytes.
 */
final class LargeObjectClob implements NClob {

    private final LargeObjectContent content;
    private final Charset charset;
    private boolean freed;

    LargeObjectClob(LargeObjectContent content, Charset charset) {
        this.content = content;
        this.charset = charset;
    }

    /** The OID this clob refers to, which is what binding it as a parameter writes. */
    long oid() {
        return content.oid();
    }

    @Override
    public long length() throws SQLException {
        requireUsable();
        return content.length();
    }

    @Override
    public String getSubString(long pos, int length) throws SQLException {
        requireUsable();
        requirePosition(pos);
        if (length < 0) {
            throw new SQLException("length must not be negative: " + length);
        }
        return new String(content.getBytes(pos, length), charset);
    }

    @Override
    public Reader getCharacterStream() throws SQLException {
        requireUsable();
        return new java.io.InputStreamReader(content.inputStream(1, Long.MAX_VALUE), charset);
    }

    @Override
    public Reader getCharacterStream(long pos, long length) throws SQLException {
        requireUsable();
        requirePosition(pos);
        return new StringReader(getSubString(pos, (int) Math.min(length, Integer.MAX_VALUE)));
    }

    @Override
    public InputStream getAsciiStream() throws SQLException {
        requireUsable();
        return content.inputStream(1, Long.MAX_VALUE);
    }

    @Override
    public long position(String searchstr, long start) throws SQLException {
        requireUsable();
        requirePosition(start);
        return content.position(searchstr.getBytes(charset), start);
    }

    @Override
    public long position(Clob searchstr, long start) throws SQLException {
        return position(searchstr.getSubString(1, (int) searchstr.length()), start);
    }

    @Override
    public int setString(long pos, String str) throws SQLException {
        requireUsable();
        requirePosition(pos);
        byte[] bytes = str.getBytes(charset);
        content.setBytes(pos, bytes, 0, bytes.length);
        return str.length();
    }

    @Override
    public int setString(long pos, String str, int offset, int len) throws SQLException {
        return setString(pos, str.substring(offset, offset + len));
    }

    @Override
    public OutputStream setAsciiStream(long pos) throws SQLException {
        requireUsable();
        requirePosition(pos);
        return content.outputStream(pos);
    }

    @Override
    public Writer setCharacterStream(long pos) throws SQLException {
        requireUsable();
        requirePosition(pos);
        return new java.io.OutputStreamWriter(content.outputStream(pos), charset);
    }

    @Override
    public void truncate(long len) throws SQLException {
        requireUsable();
        if (len < 0) {
            throw new SQLException("truncate length must not be negative: " + len);
        }
        content.truncate(len);
    }

    /** Releases the handle; the large object itself is deleted by {@code lo_unlink}, not by this. */
    @Override
    public void free() {
        freed = true;
    }

    private void requireUsable() throws SQLException {
        if (freed) {
            throw new SQLException("this Clob has been freed");
        }
    }

    private static void requirePosition(long pos) throws SQLException {
        if (pos < 1) {
            throw new SQLException("position must be 1 or greater, got " + pos);
        }
    }
}
