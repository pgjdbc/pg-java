package org.postgresql.copy;

import java.io.IOException;
import java.io.OutputStream;
import java.sql.SQLException;
import org.postgresql.PGConnection;
import org.postgresql.util.ByteStreamWriter;

/**
 * pgjdbc-compatible {@code org.postgresql.copy.PGCopyOutputStream} (N4.3): an {@link OutputStream}
 * view of a {@code COPY ... FROM STDIN}, doubling as the underlying {@link CopyIn}. Closing the
 * stream ends the copy.
 */
public class PGCopyOutputStream extends OutputStream implements CopyIn {

    private CopyIn op;
    private final byte[] copyBuffer;
    private final byte[] singleByteBuffer = new byte[1];
    private int at;

    /** Starts {@code sql} (a {@code COPY ... FROM STDIN}) on {@code connection}. */
    public PGCopyOutputStream(PGConnection connection, String sql) throws SQLException {
        this(connection, sql, CopyManager.DEFAULT_BUFFER_SIZE);
    }

    /** Starts {@code sql} on {@code connection} with a {@code bufferSize}-byte write buffer. */
    public PGCopyOutputStream(PGConnection connection, String sql, int bufferSize) throws SQLException {
        this(connection.getCopyAPI().copyIn(sql), bufferSize);
    }

    /** Wraps an already-started copy operation. */
    public PGCopyOutputStream(CopyIn op) {
        this(op, CopyManager.DEFAULT_BUFFER_SIZE);
    }

    /** Wraps an already-started copy operation with a {@code bufferSize}-byte write buffer. */
    public PGCopyOutputStream(CopyIn op, int bufferSize) {
        this.op = op;
        copyBuffer = new byte[bufferSize];
    }

    private void checkClosed() throws IOException {
        if (op == null) {
            throw new IOException("This copy stream is closed.");
        }
    }

    @Override
    public void write(int b) throws IOException {
        checkClosed();
        singleByteBuffer[0] = (byte) b;
        write(singleByteBuffer, 0, 1);
    }

    @Override
    public void write(byte[] buf) throws IOException {
        write(buf, 0, buf.length);
    }

    @Override
    public void write(byte[] buf, int off, int siz) throws IOException {
        checkClosed();
        try {
            writeToCopy(buf, off, siz);
        } catch (SQLException e) {
            throw new IOException("Write to copy failed.", e);
        }
    }

    @Override
    public void writeToCopy(byte[] buf, int off, int siz) throws SQLException {
        if (at > 0 && siz > copyBuffer.length - at) {
            // The new data does not fit behind what is buffered; drain the buffer first.
            flushCopy();
        }
        if (siz > copyBuffer.length) {
            op.writeToCopy(buf, off, siz);
        } else {
            System.arraycopy(buf, off, copyBuffer, at, siz);
            at += siz;
        }
    }

    @Override
    public void writeToCopy(ByteStreamWriter from) throws SQLException {
        flushCopy();
        op.writeToCopy(from);
    }

    @Override
    public void flush() throws IOException {
        checkClosed();
        try {
            flushCopy();
        } catch (SQLException e) {
            throw new IOException("Unable to flush stream", e);
        }
    }

    @Override
    public void flushCopy() throws SQLException {
        if (at > 0) {
            op.writeToCopy(copyBuffer, 0, at);
            at = 0;
        }
        op.flushCopy();
    }

    @Override
    public void close() throws IOException {
        if (op == null) {
            return;
        }
        if (op.isActive()) {
            try {
                endCopy();
            } catch (SQLException e) {
                throw new IOException("Ending write to copy failed.", e);
            }
        }
        op = null;
    }

    @Override
    public long endCopy() throws SQLException {
        flushCopy();
        return op.endCopy();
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
