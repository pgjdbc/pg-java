package org.postgresql.copy;

import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import org.postgresql.PGConnection;

/**
 * pgjdbc-compatible {@code org.postgresql.copy.PGCopyInputStream} (N4.3): an {@link InputStream}
 * view of a {@code COPY ... TO STDOUT}, doubling as the underlying {@link CopyOut}.
 */
public class PGCopyInputStream extends InputStream implements CopyOut {

    private CopyOut op;
    private byte[] buf;
    private int at;
    private int len;

    /** Starts {@code sql} (a {@code COPY ... TO STDOUT}) on {@code connection} and streams it. */
    public PGCopyInputStream(PGConnection connection, String sql) throws SQLException {
        this(connection.getCopyAPI().copyOut(sql));
    }

    /** Streams an already-started copy operation. */
    public PGCopyInputStream(CopyOut op) {
        this.op = op;
    }

    private boolean gotBuf() throws IOException {
        if (at >= len) {
            try {
                buf = op.readFromCopy();
            } catch (SQLException e) {
                throw new IOException("Copy failed with error: " + e.getMessage(), e);
            }
            at = 0;
            len = buf == null ? -1 : buf.length;
            return buf != null;
        }
        return buf != null;
    }

    private void checkClosed() throws IOException {
        if (op == null) {
            throw new IOException("This copy stream is closed.");
        }
    }

    @Override
    public int available() throws IOException {
        checkClosed();
        return buf != null ? len - at : 0;
    }

    @Override
    public int read() throws IOException {
        checkClosed();
        return gotBuf() ? (buf[at++] & 0xFF) : -1;
    }

    @Override
    public int read(byte[] b) throws IOException {
        return read(b, 0, b.length);
    }

    @Override
    public int read(byte[] b, int off, int siz) throws IOException {
        checkClosed();
        int got = 0;
        boolean didReadSomething = false;
        while (got < siz && (didReadSomething = gotBuf())) {
            int n = Math.min(siz - got, len - at);
            System.arraycopy(buf, at, b, off + got, n);
            at += n;
            got += n;
        }
        return got == 0 && !didReadSomething ? -1 : got;
    }

    /**
     * Returns the current buffered chunk remainder, or the next chunk; {@code null} at the end. The
     * array belongs to the caller: a whole chunk is handed over as is, but only once it is marked
     * consumed, and the stream reads the next chunk into a new array, never into this one.
     */
    @Override
    public byte[] readFromCopy() throws SQLException {
        byte[] result = null;
        try {
            if (gotBuf()) {
                if (at > 0 || len < buf.length) {
                    result = new byte[len - at];
                    System.arraycopy(buf, at, result, 0, len - at);
                } else {
                    result = buf;
                }
                at = len; // either way, the buffered chunk is consumed
            }
        } catch (IOException e) {
            throw new SQLException(e.getMessage(), e);
        }
        return result;
    }

    @Override
    public byte[] readFromCopy(boolean block) throws SQLException {
        return readFromCopy();
    }

    @Override
    public void close() throws IOException {
        if (op == null) {
            return;
        }
        if (op.isActive()) {
            try {
                op.cancelCopy();
            } catch (SQLException e) {
                throw new IOException("Failed to close copy reader.", e);
            }
        }
        op = null;
    }

    @Override
    public void cancelCopy() throws SQLException {
        op.cancelCopy();
    }

    @Override
    public int getFieldCount() {
        return op.getFieldCount();
    }

    @Override
    public int getFieldFormat(int field) {
        return op.getFieldFormat(field);
    }

    @Override
    public int getFormat() {
        return op.getFormat();
    }

    @Override
    public boolean isActive() {
        return op != null && op.isActive();
    }

    @Override
    public long getHandledRowCount() {
        return op.getHandledRowCount();
    }
}
