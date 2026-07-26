package org.postgresql.client.core;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.message.FieldDescription;
import org.postgresql.client.protocol.message.RowDescription;

/**
 * A {@link RowMetadata} backed by a RowDescription; column indices are 1-based. Stored as parallel
 * arrays rather than a list of per-column objects (task 15): the hot row-access path reads a column's
 * format and type OID straight from the arrays, and the {@link ColumnMetadata} objects (and their
 * list) are materialized lazily only when the public {@link #columns()}/{@link #column(int)} API is
 * called, so a result whose caller never inspects the metadata allocates none of them.
 */
final class SimpleRowMetadata implements RowMetadata {

    static final SimpleRowMetadata EMPTY =
            new SimpleRowMetadata(new String[0], new int[0], new int[0], new int[0], new int[0], new int[0]);

    private final String[] names;
    private final int[] typeOids;
    private final int[] typeModifiers;
    private final int[] tableOids;
    private final int[] attnums;
    private final int[] formats;

    // Lazily materialized column objects (only when columns()/column() is asked for) and label maps.
    // The metadata is shared across a result's rows (rows are transient, ADR-0005) and the driver is
    // single-threaded per connection, so no synchronization is needed.
    private @Nullable List<ColumnMetadata> columns;
    private @Nullable Map<String, Integer> exactNameIndex;
    private @Nullable Map<String, Integer> lowerNameIndex;

    private SimpleRowMetadata(
            String[] names, int[] typeOids, int[] typeModifiers, int[] tableOids, int[] attnums, int[] formats) {
        this.names = names;
        this.typeOids = typeOids;
        this.typeModifiers = typeModifiers;
        this.tableOids = tableOids;
        this.attnums = attnums;
        this.formats = formats;
    }

    static SimpleRowMetadata of(RowDescription description) {
        int n = description.fieldCount();
        if (n == 0) {
            return EMPTY;
        }
        String[] names = new String[n];
        int[] typeOids = new int[n];
        int[] typeModifiers = new int[n];
        int[] tableOids = new int[n];
        int[] attnums = new int[n];
        int[] formats = new int[n];
        int i = 0;
        for (FieldDescription field : description.fields()) {
            names[i] = field.name();
            typeOids[i] = field.typeOid();
            typeModifiers[i] = field.typeModifier();
            tableOids[i] = field.tableOid();
            attnums[i] = field.columnAttributeNumber();
            formats[i] = field.formatCode();
            i++;
        }
        return new SimpleRowMetadata(names, typeOids, typeModifiers, tableOids, attnums, formats);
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
        int[] formats = new int[count];
        for (int i = 0; i < count; i++) {
            formats[i] = resultFormatCodes.length == 0 ? ProtocolConstants.FORMAT_TEXT : resultFormatCodes[i];
        }
        if (base instanceof SimpleRowMetadata m) {
            // Reuse the source arrays (immutable, shared) and swap only the formats.
            return new SimpleRowMetadata(m.names, m.typeOids, m.typeModifiers, m.tableOids, m.attnums, formats);
        }
        String[] names = new String[count];
        int[] typeOids = new int[count];
        int[] typeModifiers = new int[count];
        int[] tableOids = new int[count];
        int[] attnums = new int[count];
        for (int i = 0; i < count; i++) {
            ColumnMetadata column = base.column(i + 1);
            names[i] = column.name();
            typeOids[i] = column.typeOid();
            typeModifiers[i] = column.typeModifier();
            tableOids[i] = column.tableOid();
            attnums[i] = column.columnAttributeNumber();
        }
        return new SimpleRowMetadata(names, typeOids, typeModifiers, tableOids, attnums, formats);
    }

    @Override
    public int columnCount() {
        return names.length;
    }

    @Override
    public ColumnMetadata column(int columnIndex) {
        return columns().get(columnIndex - 1);
    }

    @Override
    public List<ColumnMetadata> columns() {
        if (columns == null) {
            ColumnMetadata[] cols = new ColumnMetadata[names.length];
            for (int i = 0; i < cols.length; i++) {
                cols[i] = new SimpleColumnMetadata(
                        names[i], typeOids[i], typeModifiers[i], tableOids[i], attnums[i], formats[i]);
            }
            columns = List.of(cols);
        }
        return columns;
    }

    @Override
    public int columnFormat(int columnIndex) {
        return formats[columnIndex - 1];
    }

    @Override
    public int columnTypeOid(int columnIndex) {
        return typeOids[columnIndex - 1];
    }

    @Override
    public int indexOf(String columnName) {
        Map<String, Integer> exact = exactNameIndex;
        Map<String, Integer> lower = lowerNameIndex;
        if (exact == null || lower == null) {
            exact = new HashMap<>(Math.max(1, names.length * 2));
            lower = new HashMap<>(Math.max(1, names.length * 2));
            // First match wins for duplicate labels: only the first (lowest) index is kept.
            for (int i = 0; i < names.length; i++) {
                exact.putIfAbsent(names[i], i + 1);
                lower.putIfAbsent(names[i].toLowerCase(Locale.ROOT), i + 1);
            }
            exactNameIndex = exact;
            lowerNameIndex = lower;
        }
        Integer position = exact.get(columnName);
        if (position == null) {
            position = lower.get(columnName.toLowerCase(Locale.ROOT));
        }
        return position == null ? -1 : position;
    }
}
