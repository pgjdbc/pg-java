package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.message.FieldDescription;
import com.jackdb.pgjava.protocol.message.RowDescription;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A {@link RowMetadata} backed by a RowDescription; column indices are 1-based. */
final class SimpleRowMetadata implements RowMetadata {

    static final SimpleRowMetadata EMPTY = new SimpleRowMetadata(List.of());

    private final List<ColumnMetadata> columns;

    // Lazily built label -> 1-based index maps, first match wins in each: an exact-case map
    // consulted first, then a case-insensitive (Locale.ROOT) fallback -- so a label differing from
    // another column's only by case resolves to its own column (pgjdbc's precedence). Built once
    // per result set on the first label lookup; the metadata is shared across all rows (rows are
    // transient, ADR-0005), so this amortizes the O(columns) scan across the whole result set. The
    // driver is single-threaded per connection, so no synchronization is needed.
    private Map<String, Integer> exactNameIndex;
    private Map<String, Integer> lowerNameIndex;

    private SimpleRowMetadata(List<ColumnMetadata> columns) {
        this.columns = columns;
    }

    static SimpleRowMetadata of(RowDescription description) {
        // Fill the exact-sized array once and wrap it, instead of growing an ArrayList and then
        // List.copyOf-ing it into a second backing array (task 12).
        ColumnMetadata[] columns = new ColumnMetadata[description.fieldCount()];
        int i = 0;
        for (FieldDescription field : description.fields()) {
            columns[i++] = new SimpleColumnMetadata(
                    field.name(),
                    field.typeOid(),
                    field.typeModifier(),
                    field.tableOid(),
                    field.columnAttributeNumber(),
                    field.formatCode());
        }
        return new SimpleRowMetadata(List.of(columns));
    }

    /**
     * A copy of {@code base} with each column's wire format replaced by {@code resultFormatCodes} (the
     * formats this statement's {@code Bind} actually requests). The named prepared path skips the
     * portal {@code Describe} (task 1), so it seeds the execute-time metadata from the prepare-time
     * statement Describe -- which always reports text -- adjusted to the Bind's chosen formats so
     * binary columns decode correctly. An empty {@code resultFormatCodes} (the compact all-text case)
     * leaves every column text.
     */
    static RowMetadata withResultFormats(RowMetadata base, int[] resultFormatCodes) {
        int count = base.columnCount();
        if (count == 0) {
            return EMPTY;
        }
        ColumnMetadata[] columns = new ColumnMetadata[count];
        for (int i = 0; i < count; i++) {
            ColumnMetadata column = base.column(i + 1);
            int format = resultFormatCodes.length == 0 ? ProtocolConstants.FORMAT_TEXT : resultFormatCodes[i];
            columns[i] = new SimpleColumnMetadata(
                    column.name(),
                    column.typeOid(),
                    column.typeModifier(),
                    column.tableOid(),
                    column.columnAttributeNumber(),
                    format);
        }
        return new SimpleRowMetadata(List.of(columns));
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
        if (exactNameIndex == null) {
            Map<String, Integer> exact = new HashMap<>(Math.max(1, columns.size() * 2));
            Map<String, Integer> lower = new HashMap<>(Math.max(1, columns.size() * 2));
            // First match wins for duplicate labels: only the first (lowest) index is kept.
            for (int i = 0; i < columns.size(); i++) {
                String name = columns.get(i).name();
                exact.putIfAbsent(name, i + 1);
                lower.putIfAbsent(name.toLowerCase(Locale.ROOT), i + 1);
            }
            exactNameIndex = exact;
            lowerNameIndex = lower;
        }
        Integer position = exactNameIndex.get(columnName);
        if (position == null) {
            position = lowerNameIndex.get(columnName.toLowerCase(Locale.ROOT));
        }
        return position == null ? -1 : position;
    }
}
