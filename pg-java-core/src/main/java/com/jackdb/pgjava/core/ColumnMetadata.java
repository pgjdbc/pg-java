package com.jackdb.pgjava.core;

/**
 * Metadata for one result column (interface-only skeleton, ADR-0006).
 */
public interface ColumnMetadata {

    /** The column or alias name. */
    String name();

    /** The OID of the column's PostgreSQL data type. */
    int typeOid();

    /** The type modifier ({@code atttypmod}), or -1 if none. */
    int typeModifier();
}
