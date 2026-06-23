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

    /**
     * The OID of the table this column is a direct reference to, or 0 when the column is not a
     * simple table reference (e.g. an expression, literal, or aggregate). Synthetic metadata that
     * has no underlying table reports 0.
     */
    default int tableOid() {
        return 0;
    }

    /**
     * The column's attribute number ({@code attnum}) within its source table, or 0 when not
     * applicable (a non-table column, or synthetic metadata).
     */
    default int columnAttributeNumber() {
        return 0;
    }
}
