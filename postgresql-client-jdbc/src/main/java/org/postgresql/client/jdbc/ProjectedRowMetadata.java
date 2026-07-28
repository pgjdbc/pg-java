package org.postgresql.client.jdbc;

import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;

/**
 * A view of another result's columns, keeping only the selected ones and in the order given
 * (N3.10). Used to narrow a {@code RETURNING *} generated-keys result to the ordinals the caller
 * asked for.
 */
final class ProjectedRowMetadata implements RowMetadata {

    private final RowMetadata source;
    /** 0-based indices into {@code source}, in output order. */
    private final int[] columns;

    private final List<ColumnMetadata> columnList;

    ProjectedRowMetadata(RowMetadata source, int[] columns) {
        this.source = source;
        this.columns = columns.clone();
        List<ColumnMetadata> list = new ArrayList<>(columns.length);
        for (int column : this.columns) {
            list.add(source.column(column + 1));
        }
        this.columnList = List.copyOf(list);
    }

    @Override
    public int columnCount() {
        return columns.length;
    }

    @Override
    public ColumnMetadata column(int columnIndex) {
        return source.column(sourceIndex(columnIndex));
    }

    @Override
    public List<ColumnMetadata> columns() {
        return columnList;
    }

    @Override
    public int indexOf(String columnName) {
        for (int i = 0; i < columns.length; i++) {
            if (columnList.get(i).name().equalsIgnoreCase(columnName)) {
                return i + 1;
            }
        }
        return -1;
    }

    @Override
    public int columnFormat(int columnIndex) {
        return source.columnFormat(sourceIndex(columnIndex));
    }

    @Override
    public int columnTypeOid(int columnIndex) {
        return source.columnTypeOid(sourceIndex(columnIndex));
    }

    /** The 1-based source index behind a 1-based projected index. */
    private int sourceIndex(int columnIndex) {
        if (columnIndex < 1 || columnIndex > columns.length) {
            throw new IndexOutOfBoundsException("column " + columnIndex + " of " + columns.length);
        }
        return columns[columnIndex - 1] + 1;
    }

    /** Narrows each row to the same columns, in the same order. */
    static List<Object[]> project(List<Object[]> rows, int[] columns) {
        List<Object[]> projected = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            Object[] narrowed = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                narrowed[i] = row[columns[i]];
            }
            projected.add(narrowed);
        }
        return projected;
    }
}
