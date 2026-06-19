package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import com.jackdb.pgjava.protocol.message.DataRow;
import java.nio.charset.StandardCharsets;

/**
 * A transient {@link Row} over a simple-query {@link DataRow}, exposing values in the
 * server's text format (ADR-0005). Column indices are 1-based; a SQL NULL yields
 * {@code null} from the typed getters. Binary/type-aware decoding arrives with the value
 * codecs (Phase 10).
 */
final class SimpleRow implements Row {

    private final RowMetadata metadata;
    private DataRow dataRow;

    SimpleRow(RowMetadata metadata) {
        this.metadata = metadata;
    }

    /** Points this row at the next DataRow (reused across rows; transient per ADR-0005). */
    void update(DataRow dataRow) {
        this.dataRow = dataRow;
    }

    @Override
    public int columnCount() {
        return dataRow.columnCount();
    }

    @Override
    public int indexOf(String columnName) {
        return metadata.indexOf(columnName);
    }

    @Override
    public boolean isNull(int columnIndex) {
        return dataRow.isNull(columnIndex - 1);
    }

    @Override
    public String getString(int columnIndex) {
        ByteSlice slice = dataRow.column(columnIndex - 1);
        return slice == null ? null : new String(slice.array(), slice.offset(), slice.length(), StandardCharsets.UTF_8);
    }

    @Override
    public String getString(String columnName) {
        return getString(requireColumn(columnName));
    }

    @Override
    public Boolean getBoolean(int columnIndex) {
        String value = getString(columnIndex);
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "t", "true", "1", "y", "yes", "on" -> Boolean.TRUE;
            case "f", "false", "0", "n", "no", "off" -> Boolean.FALSE;
            default -> throw new PgException("cannot convert column " + columnIndex + " to boolean: " + value);
        };
    }

    @Override
    public Integer getInt(int columnIndex) {
        String value = getString(columnIndex);
        return value == null ? null : parse(columnIndex, value, "int", Integer::valueOf);
    }

    @Override
    public Long getLong(int columnIndex) {
        String value = getString(columnIndex);
        return value == null ? null : parse(columnIndex, value, "long", Long::valueOf);
    }

    @Override
    public Double getDouble(int columnIndex) {
        String value = getString(columnIndex);
        return value == null ? null : parse(columnIndex, value, "double", Double::valueOf);
    }

    @Override
    public byte[] getBytes(int columnIndex) {
        ByteSlice slice = dataRow.column(columnIndex - 1);
        return slice == null ? null : slice.toByteArray();
    }

    @Override
    public Object getObject(int columnIndex) {
        // Text-format default for M1; type-aware getObject arrives with the codecs.
        return getString(columnIndex);
    }

    @Override
    public <T> T get(int columnIndex, Class<T> type) {
        Object value;
        if (type == String.class) {
            value = getString(columnIndex);
        } else if (type == byte[].class) {
            value = getBytes(columnIndex);
        } else if (type == Integer.class) {
            value = getInt(columnIndex);
        } else if (type == Long.class) {
            value = getLong(columnIndex);
        } else if (type == Double.class) {
            value = getDouble(columnIndex);
        } else if (type == Boolean.class) {
            value = getBoolean(columnIndex);
        } else {
            throw new PgException("unsupported target type for column " + columnIndex + ": " + type.getName());
        }
        return type.cast(value);
    }

    private int requireColumn(String columnName) {
        int index = metadata.indexOf(columnName);
        if (index < 0) {
            throw new PgException("no such column: " + columnName);
        }
        return index;
    }

    private static <T> T parse(
            int columnIndex, String value, String target, java.util.function.Function<String, T> fn) {
        try {
            return fn.apply(value.trim());
        } catch (NumberFormatException e) {
            throw new PgException("cannot convert column " + columnIndex + " to " + target + ": " + value, e);
        }
    }
}
