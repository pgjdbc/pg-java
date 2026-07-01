package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.FieldDescription;
import com.jackdb.pgjava.protocol.message.RowDescription;
import java.util.ArrayList;
import java.util.List;

/** A {@link RowMetadata} backed by a RowDescription; column indices are 1-based. */
final class SimpleRowMetadata implements RowMetadata {

    static final SimpleRowMetadata EMPTY = new SimpleRowMetadata(List.of());

    private final List<ColumnMetadata> columns;

    private SimpleRowMetadata(List<ColumnMetadata> columns) {
        this.columns = columns;
    }

    static SimpleRowMetadata of(RowDescription description) {
        List<ColumnMetadata> columns = new ArrayList<>(description.fieldCount());
        for (FieldDescription field : description.fields()) {
            columns.add(new SimpleColumnMetadata(
                    field.name(),
                    field.typeOid(),
                    field.typeModifier(),
                    field.tableOid(),
                    field.columnAttributeNumber(),
                    field.formatCode()));
        }
        return new SimpleRowMetadata(List.copyOf(columns));
    }

    @Override
    public int columnCount() {
        return columns.size();
    }

    @Override
    public ColumnMetadata column(int columnIndex) {
        return columns.get(columnIndex - 1);
    }

    @Override
    public List<ColumnMetadata> columns() {
        return columns;
    }

    @Override
    public int indexOf(String columnName) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equalsIgnoreCase(columnName)) {
                return i + 1;
            }
        }
        return -1;
    }
}
