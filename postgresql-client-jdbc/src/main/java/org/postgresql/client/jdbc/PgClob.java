package org.postgresql.client.jdbc;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.NClob;
import java.sql.SQLException;

/**
 * A simple in-memory {@link java.sql.Clob}/{@link NClob} (C23.16) backed by a {@link StringBuilder}.
 * Read instances wrap a text value; {@code createClob}/{@code createNClob} return empty, growable
 * ones. The whole value lives in memory (ADR-0005).
 */
final class PgClob implements NClob {

    private final StringBuilder data;

    PgClob(String value) {
        this.data = new StringBuilder(value == null ? "" : value);
    }

    String value() {
        return data.toString();
    }

    @Override
    public long length() {
        return data.length();
    }

    @Override
    public String getSubString(long pos, int length) throws SQLException {
        int start = checkPosition(pos);
        int end = (int) Math.min((long) start + length, data.length());
        return data.substring(start, Math.max(start, end));
    }

    @Override
    public Reader getCharacterStream() {
        return new StringReader(data.toString());
    }

    @Override
    public Reader getCharacterStream(long pos, long length) throws SQLException {
        return new StringReader(getSubString(pos, (int) length));
    }

    @Override
    public InputStream getAsciiStream() {
        return new java.io.ByteArrayInputStream(data.toString().getBytes(StandardCharsets.US_ASCII));
    }

    @Override
    public long position(String searchstr, long start) throws SQLException {
        int index = data.indexOf(searchstr, checkPosition(start));
        return index < 0 ? -1 : index + 1L;
    }

    @Override
    public long position(java.sql.Clob searchstr, long start) throws SQLException {
        return position(searchstr.getSubString(1, (int) searchstr.length()), start);
    }

    @Override
    public int setString(long pos, String str) throws SQLException {
        return setString(pos, str, 0, str.length());
    }

    @Override
    public int setString(long pos, String str, int offset, int len) throws SQLException {
        int start = (int) (pos - 1);
        if (pos < 1) {
            throw new SQLException("position must be >= 1");
        }
        while (data.length() < start) {
            data.append(' ');
        }
        data.replace(start, Math.min(data.length(), start + len), str.substring(offset, offset + len));
        return len;
    }

    @Override
    public OutputStream setAsciiStream(long pos) throws SQLException {
        throw new SQLException("setAsciiStream is not supported on an in-memory clob");
    }

    @Override
    public Writer setCharacterStream(long pos) throws SQLException {
        int start = (int) (pos - 1);
        if (pos < 1) {
            throw new SQLException("position must be >= 1");
        }
        return new Writer() {
            private int cursor = start;

            @Override
            public void write(char[] cbuf, int off, int length) {
                while (data.length() < cursor) {
                    data.append(' ');
                }
                data.replace(cursor, Math.min(data.length(), cursor + length), new String(cbuf, off, length));
                cursor += length;
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
    }

    @Override
    public void truncate(long len) throws SQLException {
        if (len < 0 || len > data.length()) {
            throw new SQLException("invalid truncate length: " + len);
        }
        data.setLength((int) len);
    }

    @Override
    public void free() {
        data.setLength(0);
    }

    private int checkPosition(long pos) throws SQLException {
        if (pos < 1 || pos > data.length() + 1) {
            throw new SQLException("position out of range: " + pos);
        }
        return (int) (pos - 1);
    }
}
