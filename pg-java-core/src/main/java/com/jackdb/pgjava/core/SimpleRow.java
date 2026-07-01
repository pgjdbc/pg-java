package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.codec.Codec;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import com.jackdb.pgjava.protocol.message.DataRow;

/**
 * A transient {@link Row} over a {@link DataRow} (ADR-0005). Column indices are 1-based; a SQL
 * NULL yields {@code null} from the typed getters. {@link #getObject} and {@link #get} resolve the
 * column's codec from the connection registry by type OID and decode into its natural Java type
 * (ADR-0011), honoring the per-column wire format reported by the {@code RowDescription} (text or
 * binary). The simple-query path is always text; binary columns arrive only when a bind requested
 * them (extended protocol).
 */
final class SimpleRow implements Row {

    private final RowMetadata metadata;
    private final CoreConnection connection;
    private DataRow dataRow;

    SimpleRow(RowMetadata metadata, CoreConnection connection) {
        this.metadata = metadata;
        this.connection = connection;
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
        if (slice == null) {
            return null;
        }
        ColumnMetadata column = metadata.column(columnIndex);
        if (column.format() == ProtocolConstants.FORMAT_BINARY) {
            // A binary column's bytes are not text; decode via its codec, then render as a string.
            // This keeps the numeric getters (which route through getString) correct on binary rows.
            Object value = connection
                    .codecs()
                    .forOid(column.typeOid())
                    .decode(slice, column.format(), connection.codecContext());
            return value instanceof byte[] bytes
                    ? new String(bytes, connection.codecContext().encoding())
                    : String.valueOf(value);
        }
        // Text format: decode with the live session client_encoding (ADR-0011), not a hardcoded
        // charset, so a non-UTF8 session does not return mojibake; the codec path uses the same context.
        return new String(
                slice.array(),
                slice.offset(),
                slice.length(),
                connection.codecContext().encoding());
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
        ByteSlice slice = dataRow.column(columnIndex - 1);
        if (slice == null) {
            return null;
        }
        ColumnMetadata column = metadata.column(columnIndex);
        Codec<?> codec = connection.codecs().forOid(column.typeOid());
        return codec.decode(slice, column.format(), connection.codecContext());
    }

    @Override
    public <T> T get(int columnIndex, Class<T> type) {
        ByteSlice slice = dataRow.column(columnIndex - 1);
        if (slice == null) {
            return null;
        }
        // Prefer a codec registered for the requested Java type, decoding with the column's format.
        Codec<T> codec = connection.codecs().forType(type);
        if (codec != null) {
            return type.cast(codec.decode(slice, metadata.column(columnIndex).format(), connection.codecContext()));
        }
        // Fall back to the built-in scalar conversions for types without a registered codec.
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
