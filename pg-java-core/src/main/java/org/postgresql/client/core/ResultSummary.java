package org.postgresql.client.core;

import java.util.OptionalLong;

/**
 * The outcome of an executed command, derived from its {@code CommandComplete} tag
 * (interface-only skeleton, ADR-0006).
 */
public interface ResultSummary {

    /** The SQL command (for example {@code SELECT}, {@code INSERT}, {@code CREATE TABLE}). */
    String command();

    /** The number of rows affected or returned, or empty if the command reports none. */
    OptionalLong affectedRows();

    /** The inserted row's OID for a single-row INSERT into a table with OIDs, else empty. */
    OptionalLong insertOid();

    /**
     * The number of rows affected or returned, or {@code other} if the command reports none.
     * Equivalent to {@code affectedRows().orElse(other)} but without boxing an {@link OptionalLong}
     * for callers (such as the JDBC update-count path) that only need the primitive.
     */
    default long affectedRowsOrElse(long other) {
        return affectedRows().orElse(other);
    }
}
