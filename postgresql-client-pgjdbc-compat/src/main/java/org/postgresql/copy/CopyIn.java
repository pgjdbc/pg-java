package org.postgresql.copy;

import java.sql.SQLException;
import org.postgresql.util.ByteStreamWriter;

/**
 * pgjdbc-compatible {@code COPY ... FROM STDIN} handle (N4.3), matching
 * {@code org.postgresql.copy.CopyIn}. Obtain one from {@link CopyManager#copyIn(String)}.
 */
public interface CopyIn extends CopyOperation {

    /** Sends {@code siz} bytes of {@code buf} starting at {@code off} to the server. */
    void writeToCopy(byte[] buf, int off, int siz) throws SQLException;

    /** Sends the bytes produced by {@code from} to the server. */
    void writeToCopy(ByteStreamWriter from) throws SQLException;

    /** Forces any client-buffered data onto the wire. */
    void flushCopy() throws SQLException;

    /** Finishes the copy and returns the number of rows the server reported. */
    long endCopy() throws SQLException;
}
