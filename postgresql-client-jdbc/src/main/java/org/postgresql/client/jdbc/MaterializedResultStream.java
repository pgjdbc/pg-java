package org.postgresql.client.jdbc;

import java.util.List;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.ResultSummary;
import org.postgresql.client.core.Row;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.core.ScrollableResultStream;
import org.postgresql.client.core.internal.jdbc.PgBooleans;

/**
 * An in-memory {@link org.postgresql.client.core.PgResultStream} over rows already drained from the
 * wire (C23.11), each held as a decoded {@code Object[]}. Used for the paths that need a mutable
 * decoded row: generated keys (an {@code INSERT ... RETURNING} result buffered so the affected-row
 * count can be read while the keys remain available and outlive the live cursor), synthetic
 * result sets built from literal values, and updatable result sets whose rows are edited in place.
 * Read-only wire results instead use {@link org.postgresql.client.core.ScrollableResultStream#buffering}, which
 * retains raw bytes and decodes lazily (analysis-013 F1/F2/F13).
 */
final class MaterializedResultStream implements ScrollableResultStream {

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

    /** Drains a live stream into an in-memory, scrollable stream (for scroll-insensitive result sets). */
    static MaterializedResultStream drain(org.postgresql.client.core.PgResultStream live) {
        return drain(live, 0);
    }

    /**
     * Drains a live stream into an in-memory stream, retaining at most {@code maxRows} rows
     * ({@code 0} = all). Draining closes the live stream either way, which returns the connection
     * to idle -- this is what lets the default (fetch-size 0) result sets coexist across
     * statements on one connection, the interleaving model the JDBC spec prescribes.
     */
    static MaterializedResultStream drain(org.postgresql.client.core.PgResultStream live, int maxRows) {
        RowMetadata metadata = live.metadata();
        int columns = metadata.columnCount();
        List<Object[]> rows = new java.util.ArrayList<>();
        while ((maxRows <= 0 || rows.size() < maxRows) && live.next()) {
            Row source = live.currentRow();
            Object[] values = new Object[columns];
            for (int c = 0; c < columns; c++) {
                values[c] = source.getObject(c + 1);
            }
            rows.add(values);
        }
        live.close();
        return new MaterializedResultStream(metadata, rows);
    }

    @Override
    public boolean next() {
        return seek(cursor + 1);
    }

    // -- Random access for scroll-insensitive result sets (C23.16). --

    @Override
    public boolean previous() {
        return seek(cursor - 1);
    }

    @Override
    public boolean first() {
        return seek(0);
    }

    @Override
    public boolean last() {
        return seek(rows.size() - 1);
    }

    @Override
    public boolean absolute(int row) {
        if (row == 0) {
            cursor = -1;
            return false;
        }
        return seek(row > 0 ? row - 1 : rows.size() + row);
    }

    @Override
    public boolean relative(int offset) {
        return seek(cursor + offset);
    }

    @Override
    public void beforeFirst() {
        cursor = -1;
    }

    @Override
    public void afterLast() {
        cursor = rows.size();
    }

    @Override
    public int size() {
        return rows.size();
    }

    /** The backing row list (live, not a copy), for merging materialized results (batch generated keys). */
    List<Object[]> rows() {
        return rows;
    }

    // -- In-place mutation for updatable result sets (C23.16). --

    /** The backing value array of the current row, for reading key values and applying local edits. */
    Object[] currentValues() {
        return rows.get(cursor);
    }

    /** Removes the current row and steps the cursor back so a following {@code next()} resumes in order. */
    void deleteCurrentRow() {
        rows.remove(cursor);
        cursor--;
    }

    @Override
    public int rowNumber() {
        return cursor >= 0 && cursor < rows.size() ? cursor + 1 : 0;
    }

    @Override
    public boolean isBeforeFirst() {
        return cursor < 0 && !rows.isEmpty();
    }

    @Override
    public boolean isAfterLast() {
        return cursor >= rows.size() && !rows.isEmpty();
    }

    @Override
    public boolean isFirst() {
        return cursor == 0 && !rows.isEmpty();
    }

    @Override
    public boolean isLast() {
        return cursor == rows.size() - 1 && !rows.isEmpty();
    }

    private boolean seek(int target) {
        if (target < 0) {
            cursor = -1;
            return false;
        }
        if (target >= rows.size()) {
            cursor = rows.size();
            return false;
        }
        cursor = target;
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
                // Match the forward-only SimpleRow: parse the PostgreSQL token set and reject
                // anything else, rather than Boolean.valueOf's "true or silently false".
                default -> {
                    Boolean parsed = PgBooleans.parseOrNull(value.toString());
                    if (parsed == null) {
                        throw new PgException("cannot convert column " + columnIndex + " to boolean: " + value);
                    }
                    yield parsed;
                }
            };
        }

        @Override
        public Integer getInt(int columnIndex) {
            Object value = values[columnIndex - 1];
            return switch (value) {
                case null -> null;
                // Match the forward-only SimpleRow: reject an out-of-range value rather than
                // silently truncating (analysis-004 Medium/Low: scrollable getInt lost its range check).
                case Number n -> intExact(columnIndex, n);
                default -> Integer.valueOf(value.toString().trim());
            };
        }

        @Override
        public Long getLong(int columnIndex) {
            Object value = values[columnIndex - 1];
            return switch (value) {
                case null -> null;
                case Number n -> longExact(columnIndex, n);
                default -> Long.valueOf(value.toString().trim());
            };
        }

        /** Narrows a number to a long exactly, rejecting a fractional or out-of-range value. */
        private static long longExact(int columnIndex, Number n) {
            if (n instanceof java.math.BigInteger || n instanceof java.math.BigDecimal) {
                try {
                    return new java.math.BigDecimal(n.toString()).longValueExact();
                } catch (ArithmeticException e) {
                    throw new PgException(
                            "cannot convert column " + columnIndex + " to long: " + n + " is out of range");
                }
            }
            return n.longValue();
        }

        /** Narrows a number to an int exactly, rejecting an out-of-range value. */
        private static int intExact(int columnIndex, Number n) {
            long l = longExact(columnIndex, n);
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new PgException("cannot convert column " + columnIndex + " to int: " + n + " is out of range");
            }
            return (int) l;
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

        // The buffered row holds pre-decoded objects, so the primitive accessors just unbox the boxed
        // getters (mapping SQL NULL to 0/false); the boxing win is on the live SimpleRow path (task 11).
        @Override
        public int getIntPrimitive(int columnIndex) {
            Integer value = getInt(columnIndex);
            return value == null ? 0 : value;
        }

        @Override
        public long getLongPrimitive(int columnIndex) {
            Long value = getLong(columnIndex);
            return value == null ? 0L : value;
        }

        @Override
        public double getDoublePrimitive(int columnIndex) {
            Double value = getDouble(columnIndex);
            return value == null ? 0d : value;
        }

        @Override
        public boolean getBooleanPrimitive(int columnIndex) {
            Boolean value = getBoolean(columnIndex);
            return value != null && value;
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
            throw new IllegalArgumentException(
                    "cannot convert " + value.getClass().getName() + " to " + type.getName());
        }
    }
}
