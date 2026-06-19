package com.jackdb.pgjava.core;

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
}
