package org.postgresql.copy;

import com.jackdb.pgjava.core.PgCopyOutStream;
import com.jackdb.pgjava.core.PgException;
import java.sql.SQLException;
import org.postgresql.util.PSQLException;

/** pgjdbc-compatible {@code COPY ... TO STDOUT} handle (N4.3), over the core {@link PgCopyOutStream}. */
public class CopyOut {

    private final PgCopyOutStream stream;
    private boolean active = true;

    CopyOut(PgCopyOutStream stream) {
        this.stream = stream;
    }

    /** Returns the next chunk of copy data, or {@code null} once the copy is complete. */
    public byte[] readFromCopy() throws SQLException {
        try {
            byte[] chunk = stream.readChunk();
            if (chunk == null) {
                active = false;
            }
            return chunk;
        } catch (PgException e) {
            active = false;
            throw PSQLException.from(e);
        }
    }

    /** Aborts the copy and discards any remaining data. */
    public void cancelCopy() throws SQLException {
        active = false;
        stream.close();
    }

    /** Whether the copy is still in progress. */
    public boolean isActive() {
        return active;
    }

    /** The row count reported by the server ({@code COPY n}), available once the copy completes. */
    public long getHandledRowCount() {
        return stream.handledRowCount();
    }
}
