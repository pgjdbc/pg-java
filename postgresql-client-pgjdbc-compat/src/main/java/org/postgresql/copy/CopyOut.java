package org.postgresql.copy;

import java.sql.SQLException;

/**
 * pgjdbc-compatible {@code COPY ... TO STDOUT} handle (N4.3), matching
 * {@code org.postgresql.copy.CopyOut}. Obtain one from {@link CopyManager#copyOut(String)}.
 */
public interface CopyOut extends CopyOperation {

    /** Returns the next chunk of copy data, blocking as needed; {@code null} once complete. */
    byte[] readFromCopy() throws SQLException;

    /**
     * Returns the next chunk of copy data. The pg-java core reads chunks in a blocking style (it
     * runs on virtual threads), so {@code block=false} behaves the same as {@code block=true}.
     */
    byte[] readFromCopy(boolean block) throws SQLException;
}
