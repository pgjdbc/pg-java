package org.postgresql.client.jdbc;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.Blob;
import java.sql.SQLException;
import java.util.Arrays;

/**
 * A simple in-memory {@link Blob} (C23.16). Read instances wrap the bytes of a {@code bytea} value;
 * {@link java.sql.Connection#createBlob()} returns an empty, growable one the application fills in.
 * The whole value lives in memory (single-value streaming beyond rows is an open question, ADR-0005).
 */
final class PgBlob implements Blob {

    private byte[] data;

    PgBlob(byte[] data) {
        this.data = data == null ? new byte[0] : data.clone();
    }

    byte[] bytes() {
        return data;
    }

    @Override
    public long length() {
        return data.length;
    }

    @Override
    public byte[] getBytes(long pos, int length) throws SQLException {
        int start = checkPosition(pos);
        int end = (int) Math.min((long) start + length, data.length);
        return Arrays.copyOfRange(data, start, Math.max(start, end));
    }

    @Override
    public InputStream getBinaryStream() {
        return new ByteArrayInputStream(data);
    }

    @Override
    public InputStream getBinaryStream(long pos, long length) throws SQLException {
        int start = checkPosition(pos);
        int len = (int) Math.min(length, data.length - start);
        return new ByteArrayInputStream(data, start, Math.max(0, len));
    }

    @Override
    public long position(byte[] pattern, long start) throws SQLException {
        int from = checkPosition(start);
        outer:
        for (int i = from; i + pattern.length <= data.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i + 1L;
        }
        return -1;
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
        int start = (int) (pos - 1);
        if (pos < 1) {
            throw new SQLException("position must be >= 1");
        }
        if (start + len > data.length) {
            data = Arrays.copyOf(data, start + len);
        }
        System.arraycopy(bytes, offset, data, start, len);
        return len;
    }

    @Override
    public OutputStream setBinaryStream(long pos) throws SQLException {
        int start = (int) (pos - 1);
        if (pos < 1) {
            throw new SQLException("position must be >= 1");
        }
        return new OutputStream() {
            private int cursor = start;

            @Override
            public void write(int b) {
                if (cursor >= data.length) {
                    data = Arrays.copyOf(data, cursor + 1);
                }
                data[cursor++] = (byte) b;
            }
        };
    }

    @Override
    public void truncate(long len) throws SQLException {
        if (len < 0 || len > data.length) {
            throw new SQLException("invalid truncate length: " + len);
        }
        data = Arrays.copyOf(data, (int) len);
    }

    @Override
    public void free() {
        data = new byte[0];
    }

    private int checkPosition(long pos) throws SQLException {
        if (pos < 1 || pos > data.length + 1) {
            throw new SQLException("position out of range: " + pos);
        }
        return (int) (pos - 1);
    }
}
