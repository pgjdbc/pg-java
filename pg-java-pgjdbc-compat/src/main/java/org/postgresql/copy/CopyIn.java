package org.postgresql.copy;

import com.jackdb.pgjava.core.PgCopyInStream;
import com.jackdb.pgjava.core.PgException;
import java.sql.SQLException;
import org.postgresql.util.PSQLException;

/** pgjdbc-compatible {@code COPY ... FROM STDIN} handle (N4.3), over the core {@link PgCopyInStream}. */
public class CopyIn {

    private final PgCopyInStream stream;
    private boolean active = true;
    private long handledRowCount;

    CopyIn(PgCopyInStream stream) {
        this.stream = stream;
    }

    /** Sends {@code len} bytes of {@code data} starting at {@code off} to the server. */
    public void writeToCopy(byte[] data, int off, int len) throws SQLException {
        try {
            // The core copies the slice out before returning (task 16), so this need not copy first;
            // the caller may reuse {@code data} once writeToCopy returns, as pgjdbc guarantees.
            stream.write(data, off, len);
        } catch (PgException e) {
            active = false;
            throw PSQLException.from(e);
        }
    }

    /** Finishes the copy and returns the number of rows the server reported. */
    public long endCopy() throws SQLException {
        try {
            handledRowCount = stream.done();
            active = false;
            return handledRowCount;
        } catch (PgException e) {
            active = false;
            throw PSQLException.from(e);
        }
    }

    /** Aborts the copy; the server discards any rows sent so far. */
    public void cancelCopy() throws SQLException {
        active = false;
        stream.close();
    }

    /** Whether the copy is still in progress. */
    public boolean isActive() {
        return active;
    }

    /** The row count reported by {@link #endCopy()}, or {@code 0} before it completes. */
    public long getHandledRowCount() {
        return handledRowCount;
    }
}
