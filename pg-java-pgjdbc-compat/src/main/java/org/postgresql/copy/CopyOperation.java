package org.postgresql.copy;

import java.sql.SQLException;

/**
 * pgjdbc-compatible base of an in-progress COPY exchange (N4.3), matching
 * {@code org.postgresql.copy.CopyOperation}.
 *
 * <p>The pg-java core does not surface the CopyIn/CopyOutResponse field-format metadata, so
 * {@link #getFieldCount()} reports {@code 0} and the format accessors report {@code 0} (text);
 * everything else is fully functional.
 */
public interface CopyOperation {

    /** The number of fields the server announced for the copy, or {@code 0} if not surfaced. */
    int getFieldCount();

    /** The overall copy format: {@code 0} for text, {@code 1} for binary. */
    int getFormat();

    /** The per-field format: {@code 0} for text, {@code 1} for binary. */
    int getFieldFormat(int field);

    /** Whether the copy is still in progress. */
    boolean isActive();

    /** Aborts the copy; the server discards the partial data. */
    void cancelCopy() throws SQLException;

    /** The row count the server reported once the copy completed, or {@code 0} before that. */
    long getHandledRowCount();
}
