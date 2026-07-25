package org.postgresql.client.core;

import java.util.List;

/**
 * Column metadata for a result (interface-only skeleton, ADR-0006).
 */
public interface RowMetadata {

    int columnCount();

    /** The metadata for the 1-based {@code columnIndex}. */
    ColumnMetadata column(int columnIndex);

    List<ColumnMetadata> columns();

    /** The 1-based index of a column by name, or -1 if there is no such column. */
    int indexOf(String columnName);

    /**
     * The wire format of the 1-based {@code columnIndex} without materializing a {@link ColumnMetadata}.
     * Row decoding calls this per value, so the flattened backing (task 15) reads it straight from an
     * array; the default falls back to {@link #column(int)} for other implementations.
     */
    default int columnFormat(int columnIndex) {
        return column(columnIndex).format();
    }

    /** The type OID of the 1-based {@code columnIndex} without materializing a {@link ColumnMetadata}. */
    default int columnTypeOid(int columnIndex) {
        return column(columnIndex).typeOid();
    }
}
