package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.ColumnMetadata;
import com.jackdb.pgjava.core.ResultSummary;
import com.jackdb.pgjava.core.Row;
import com.jackdb.pgjava.core.RowMetadata;
import java.util.List;

/**
 * An in-memory {@link com.jackdb.pgjava.core.PgResultStream} over rows already drained from the
 * wire (C23.11). Used for generated keys: an {@code INSERT ... RETURNING} result is buffered so the
 * affected-row count can be read from the command summary while the keys remain available, and so
 * the keys outlive the live cursor and the connection can be reused.
 */
final class MaterializedResultStream implements com.jackdb.pgjava.core.PgResultStream {

    /** A shared empty column descriptor for the no-keys case. */
    static final RowMetadata EMPTY_METADATA = new RowMetadata() {
        @Override
        public int columnCount() {
            return 0;
        }

        @Override
        public ColumnMetadata column(int columnIndex) {
            throw new IndexOutOfBoundsException("no columns");
        }

        @Override
        public List<ColumnMetadata> columns() {
            return List.of();
        }

        @Override
        public int indexOf(String columnName) {
            return -1;
        }
    };

    private final RowMetadata metadata;
    private final List<Object[]> rows;
    private final MaterializedRow row;
    private int cursor = -1;

    MaterializedResultStream(RowMetadata metadata, List<Object[]> rows) {
        this.metadata = metadata;
        this.rows = rows;
        this.row = new MaterializedRow(metadata);
    }

    @Override
    public boolean next() {
        if (cursor + 1 >= rows.size()) {
            return false;
        }
        cursor++;
        row.update(rows.get(cursor));
        return true;
    }

    @Override
    public Row currentRow() {
        return row;
    }

    @Override
    public RowMetadata metadata() {
        return metadata;
    }

    @Override
    public ResultSummary summary() {
        return null;
    }

    @Override
    public void close() {
        cursor = rows.size();
    }

    /** A {@link Row} over a pre-decoded {@code Object[]} captured from a live row. */
    private static final class MaterializedRow implements Row {

        private final RowMetadata metadata;
        private Object[] values = new Object[0];

        MaterializedRow(RowMetadata metadata) {
            this.metadata = metadata;
        }

        void update(Object[] values) {
            this.values = values;
        }

        @Override
        public int columnCount() {
            return values.length;
        }

        @Override
        public int indexOf(String columnName) {
            return metadata.indexOf(columnName);
        }

        @Override
        public boolean isNull(int columnIndex) {
            return values[columnIndex - 1] == null;
        }

        @Override
        public String getString(int columnIndex) {
            Object value = values[columnIndex - 1];
            return value == null ? null : value.toString();
        }

        @Override
        public String getString(String columnName) {
            return getString(metadata.indexOf(columnName));
        }

        @Override
        public Boolean getBoolean(int columnIndex) {
            Object value = values[columnIndex - 1];
            return switch (value) {
                case null -> null;
                case Boolean b -> b;
                case Number n -> n.doubleValue() != 0;
                default -> Boolean.valueOf(value.toString());
            };
        }

        @Override
        public Integer getInt(int columnIndex) {
            Object value = values[columnIndex - 1];
            return switch (value) {
                case null -> null;
                case Number n -> n.intValue();
                default -> Integer.valueOf(value.toString().trim());
            };
        }

        @Override
        public Long getLong(int columnIndex) {
            Object value = values[columnIndex - 1];
            return switch (value) {
                case null -> null;
                case Number n -> n.longValue();
                default -> Long.valueOf(value.toString().trim());
            };
        }

        @Override
        public Double getDouble(int columnIndex) {
            Object value = values[columnIndex - 1];
            return switch (value) {
                case null -> null;
                case Number n -> n.doubleValue();
                default -> Double.valueOf(value.toString().trim());
            };
        }

        @Override
        public byte[] getBytes(int columnIndex) {
            Object value = values[columnIndex - 1];
            return value instanceof byte[] bytes ? bytes : null;
        }

        @Override
        public Object getObject(int columnIndex) {
            return values[columnIndex - 1];
        }

        @Override
        public <T> T get(int columnIndex, Class<T> type) {
            Object value = values[columnIndex - 1];
            if (value == null) {
                return null;
            }
            if (type.isInstance(value)) {
                return type.cast(value);
            }
            if (type == String.class) {
                return type.cast(value.toString());
            }
            throw new IllegalArgumentException("cannot convert " + value.getClass().getName() + " to " + type.getName());
        }
    }
}
