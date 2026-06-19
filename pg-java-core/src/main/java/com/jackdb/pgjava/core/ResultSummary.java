package com.jackdb.pgjava.core;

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
}
