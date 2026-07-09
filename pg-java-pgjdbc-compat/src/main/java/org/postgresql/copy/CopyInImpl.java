package org.postgresql.copy;

import com.jackdb.pgjava.core.PgCopyInStream;
import com.jackdb.pgjava.core.PgException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.sql.SQLException;
import org.postgresql.util.ByteStreamWriter;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/** The {@link CopyIn} implementation over the core {@link PgCopyInStream}. */
class CopyInImpl implements CopyIn {

    private final PgCopyInStream stream;
    private boolean active = true;
    private long handledRowCount;

    CopyInImpl(PgCopyInStream stream) {
        this.stream = stream;
    }

    @Override
    public void writeToCopy(byte[] buf, int off, int siz) throws SQLException {
        requireActive();
        try {
            // The core copies the slice out before returning (task 16), so this need not copy first;
            // the caller may reuse {@code buf} once writeToCopy returns, as pgjdbc guarantees.
            stream.write(buf, off, siz);
        } catch (PgException e) {
            active = false;
            throw PSQLException.from(e);
        }
    }

    @Override
    public void writeToCopy(ByteStreamWriter from) throws SQLException {
        requireActive();
        ByteArrayOutputStream collected = new ByteArrayOutputStream(Math.max(16, from.getLength()));
        try {
            from.writeTo(new ByteStreamWriter.ByteStreamTarget() {
                @Override
                public OutputStream getOutputStream() {
                    return collected;
                }
            });
        } catch (IOException e) {
            throw new PSQLException("failed to produce copy data", PSQLState.IO_ERROR, e);
        }
        byte[] data = collected.toByteArray();
        writeToCopy(data, 0, data.length);
    }

    @Override
    public void flushCopy() throws SQLException {
        // The core writes each chunk through to the socket as it is handed over, so there is
        // nothing client-buffered to force out; only the active check is meaningful.
        requireActive();
    }

    @Override
    public long endCopy() throws SQLException {
        requireActive();
        try {
            handledRowCount = stream.done();
            active = false;
            return handledRowCount;
        } catch (PgException e) {
            active = false;
            throw PSQLException.from(e);
        }
    }

    @Override
    public void cancelCopy() throws SQLException {
        active = false;
        stream.close();
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public long getHandledRowCount() {
        return handledRowCount;
    }

    @Override
    public int getFieldCount() {
        return 0;
    }

    @Override
    public int getFormat() {
        return 0;
    }

    @Override
    public int getFieldFormat(int field) {
        return 0;
    }

    private void requireActive() throws SQLException {
        if (!active) {
            throw new PSQLException("this copy operation is not active", PSQLState.OBJECT_NOT_IN_STATE);
        }
    }
}
