package org.postgresql.copy;

import java.sql.SQLException;
import org.postgresql.client.core.PgCopyOutStream;
import org.postgresql.client.core.PgException;
import org.postgresql.util.PSQLException;

/** The {@link CopyOut} implementation over the core {@link PgCopyOutStream}. */
class CopyOutImpl implements CopyOut {

    private final PgCopyOutStream stream;
    private boolean active = true;

    CopyOutImpl(PgCopyOutStream stream) {
        this.stream = stream;
    }

    @Override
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

    @Override
    public byte[] readFromCopy(boolean block) throws SQLException {
        return readFromCopy();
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
        return stream.handledRowCount();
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
}
