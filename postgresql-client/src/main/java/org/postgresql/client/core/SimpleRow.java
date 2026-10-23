package org.postgresql.client.core;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.internal.jdbc.PgBooleans;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.BinaryNumbers;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.message.DataRow;

/**
 * A transient {@link Row} over a {@link DataRow} (ADR-0005). Column indices are 1-based; a SQL
 * NULL yields {@code null} from the typed getters. {@link #getObject} and {@link #get} resolve the
 * column's codec from the connection registry by type OID and decode into its natural Java type
 * (ADR-0011), honoring the per-column wire format reported by the {@code RowDescription} (text or
 * binary). The simple-query path is always text; binary columns arrive only when a bind requested
 * them (extended protocol).
 */
final class SimpleRow implements Row {

    private static final byte[] EMPTY = new byte[0];

    private final RowMetadata metadata;
    private final PgConnection connection;
    private @Nullable DataRow dataRow;

    /**
     * A slice reused across {@link #getObject}/{@link #get}/{@link #getBytes} so decoding a non-scalar
     * value re-aims one instance instead of allocating a fresh {@link ByteSlice} per value. Safe
     * because the codecs copy out what they retain and no two column decodes overlap on a row.
     */
    private final ByteSlice reusableSlice = new ByteSlice(EMPTY, 0, 0);

    /**
     * Bumped every time this row is re-aimed at a new {@link DataRow}. Only read under the row
     * lifetime check ({@link RowExposure}); nothing else depends on it.
     */
    private int epoch;

    SimpleRow(RowMetadata metadata, PgConnection connection) {
        this.metadata = metadata;
        this.connection = connection;
    }

    /**
     * The row currently under the cursor. Null only before the first {@code update(DataRow)}, which
     * every cursor performs before handing this instance out, so a null here means a getter was
     * called with no current row.
     */
    private DataRow row() {
        DataRow current = dataRow;
        if (current == null) {
            throw new PgException("no current row; call next() first");
        }
        return current;
    }

    /**
     * The codec for a column's type. {@code defaultRegistry()} always registers a text fallback, so
     * a miss here means the registry was built without one -- a driver bug, not a data condition.
     */
    private Codec<?> codecFor(int typeOid) {
        Codec<?> codec = connection.codecs().forOid(typeOid);
        if (codec == null) {
            throw new PgException("no codec registered for type OID " + typeOid + " and no fallback");
        }
        return codec;
    }

    /**
     * The text of a column a primitive getter is reading. Those are only reached for a non-null
     * column -- the boxed getters test isNull first, and a primitive has no null to return.
     */
    private String requireText(int columnIndex) {
        return Objects.requireNonNull(getString(columnIndex), "a primitive getter reads a non-null column");
    }

    /** Re-points {@link #reusableSlice} at column {@code idx} (0-based), or returns null for SQL NULL. */
    private @Nullable ByteSlice sliceOf(int idx) {
        int length = row().columnLength(idx);
        if (length < 0) {
            return null;
        }
        return reusableSlice.set(row().payload(), row().columnOffset(idx), length);
    }

    /** Points this row at the next DataRow (reused across rows; transient per ADR-0005). */
    void update(DataRow dataRow) {
        this.dataRow = dataRow;
        epoch++;
    }

    /** The current row generation; see {@link RowExposure#currentRow}. */
    int epoch() {
        return epoch;
    }

    /** The DataRow this row currently views, for buffering an independent copy (see {@link DataRow#detach}). */
    DataRow dataRow() {
        return row();
    }

    @Override
    public int columnCount() {
        return row().columnCount();
    }

    @Override
    public int indexOf(String columnName) {
        return metadata.indexOf(columnName);
    }

    @Override
    public boolean isNull(int columnIndex) {
        return row().isNull(columnIndex - 1);
    }

    @Override
    public @Nullable String getString(int columnIndex) {
        int idx = columnIndex - 1;
        if (row().isNull(idx)) {
            return null;
        }
        if (metadata.columnFormat(columnIndex) == ProtocolConstants.FORMAT_BINARY) {
            // A binary column's bytes are not text; render via its codec. This keeps the numeric
            // getters (which route through getString) correct on binary rows.
            int typeOid = metadata.columnTypeOid(columnIndex);
            Codec<?> codec = codecFor(typeOid);
            // isNull was tested above, so the column has bytes.
            ByteSlice slice = Objects.requireNonNull(sliceOf(idx), "a non-null column has a value slice");
            if (typeOid == Oids.BYTEA) {
                // A bytea column stringifies to PostgreSQL's hex literal (\x...), matching the
                // text-format wire form, not the raw bytes reinterpreted as characters.
                byte[] bytes = (byte[]) codec.decode(slice, ProtocolConstants.FORMAT_BINARY, connection.codecContext());
                return toHexLiteral(bytes);
            }
            // Other types render through the codec's text form, which succeeds even for a wire value
            // with no representation in the codec's Java type (numeric NaN/Infinity; analysis-013 F2).
            return codec.textValue(slice, ProtocolConstants.FORMAT_BINARY, connection.codecContext());
        }
        // Text format: decode straight from the shared row payload with the live session
        // client_encoding (ADR-0011), no ByteSlice allocation; the codec path uses the same context.
        // The context decode fails loudly on bytes the encoding cannot represent (N1.19).
        return connection.codecContext().decode(row().payload(), row().columnOffset(idx), row().columnLength(idx));
    }

    @Override
    public @Nullable String getString(String columnName) {
        return getString(requireColumn(columnName));
    }

    @Override
    public @Nullable Boolean getBoolean(int columnIndex) {
        String value = getString(columnIndex);
        if (value == null) {
            return null;
        }
        Boolean parsed = PgBooleans.parseOrNull(value);
        if (parsed == null) {
            throw new PgException("cannot convert column " + columnIndex + " to boolean: " + value);
        }
        return parsed;
    }

    @Override
    public boolean getBooleanPrimitive(int columnIndex) {
        int idx = columnIndex - 1;
        if (row().isNull(idx)) {
            return false;
        }
        if (metadata.columnFormat(columnIndex) != ProtocolConstants.FORMAT_TEXT) {
            // Binary bool is a single 0/1 byte; read it directly, no codec or stringify (task 14).
            if (metadata.columnTypeOid(columnIndex) == Oids.BOOL) {
                requireBinaryWidth(idx, 1);
                return row().payload()[row().columnOffset(idx)] != 0;
            }
        } else if (row().columnLength(idx) == 1) {
            // The canonical text bool is the single byte 't'/'f' (also accept '1'/'0'); decode it
            // without materializing a String. Looser text spellings fall back to getBoolean.
            switch (row().payload()[row().columnOffset(idx)]) {
                case 't', '1' -> {
                    return true;
                }
                case 'f', '0' -> {
                    return false;
                }
                default -> {
                    /* fall through to the full string parse */
                }
            }
        }
        Boolean value = getBoolean(columnIndex);
        return value != null && value;
    }

    @Override
    public @Nullable Integer getInt(int columnIndex) {
        return row().isNull(columnIndex - 1) ? null : getIntPrimitive(columnIndex);
    }

    @Override
    public int getIntPrimitive(int columnIndex) {
        int idx = columnIndex - 1;
        if (row().isNull(idx)) {
            return 0;
        }
        if (metadata.columnFormat(columnIndex) != ProtocolConstants.FORMAT_TEXT) {
            // Binary integer types decode straight from the payload -- no codec object, no
            // stringify-reparse (task 14). Other binary types fall back to the codec/getString path.
            int typeOid = metadata.columnTypeOid(columnIndex);
            if (isBinaryInteger(typeOid)) {
                long value = binaryIntegerValue(idx, typeOid);
                if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                    throw new PgException("cannot convert column " + columnIndex + " to int: " + value);
                }
                return (int) value;
            }
            return parseIntFromText(columnIndex, requireText(columnIndex));
        }
        // Text column: parse the ASCII digits straight from the shared row payload, no allocation.
        try {
            return AsciiNumbers.parseInt(row().payload(), row().columnOffset(idx), row().columnLength(idx));
        } catch (NumberFormatException e) {
            // Reproduce the former message exactly: the untrimmed text value of the column.
            throw new PgException("cannot convert column " + columnIndex + " to int: " + getString(columnIndex), e);
        }
    }

    @Override
    public @Nullable Long getLong(int columnIndex) {
        return row().isNull(columnIndex - 1) ? null : getLongPrimitive(columnIndex);
    }

    @Override
    public long getLongPrimitive(int columnIndex) {
        int idx = columnIndex - 1;
        if (row().isNull(idx)) {
            return 0L;
        }
        if (metadata.columnFormat(columnIndex) != ProtocolConstants.FORMAT_TEXT) {
            int typeOid = metadata.columnTypeOid(columnIndex);
            if (isBinaryInteger(typeOid)) {
                return binaryIntegerValue(idx, typeOid);
            }
            return parseLongFromText(columnIndex, requireText(columnIndex));
        }
        try {
            return AsciiNumbers.parseLong(row().payload(), row().columnOffset(idx), row().columnLength(idx));
        } catch (NumberFormatException e) {
            throw new PgException("cannot convert column " + columnIndex + " to long: " + getString(columnIndex), e);
        }
    }

    @Override
    public @Nullable Double getDouble(int columnIndex) {
        return row().isNull(columnIndex - 1) ? null : getDoublePrimitive(columnIndex);
    }

    @Override
    public double getDoublePrimitive(int columnIndex) {
        int idx = columnIndex - 1;
        if (row().isNull(idx)) {
            return 0d;
        }
        if (metadata.columnFormat(columnIndex) != ProtocolConstants.FORMAT_TEXT) {
            // Binary float/double read straight from the IEEE bytes; binary integers widen to double
            // (task 14). Other binary types fall back to the codec/getString path.
            int typeOid = metadata.columnTypeOid(columnIndex);
            if (typeOid == Oids.FLOAT4 || typeOid == Oids.FLOAT8) {
                return binaryFloatValue(idx, typeOid);
            }
            if (isBinaryInteger(typeOid)) {
                return (double) binaryIntegerValue(idx, typeOid);
            }
            return parseDoubleFromText(columnIndex, requireText(columnIndex));
        }
        // Text: Double has no byte-range parser, so materialize the direct-payload ASCII value as a
        // String and parse it; the primitive still avoids boxing a Double at the JDBC boundary.
        return parseDoubleFromText(columnIndex, requireText(columnIndex));
    }

    @Override
    public byte @Nullable [] getBytes(int columnIndex) {
        // JDBC defines getBytes only for binary types; in PostgreSQL that is bytea. Core rejects any
        // other type rather than returning undefined, format-dependent bytes -- the pgjdbc-compatible
        // fallback (the value's text representation as bytes) lives one layer up in PgResultSet,
        // keeping this low-level decode spec-correct.
        if (metadata.columnTypeOid(columnIndex) != Oids.BYTEA) {
            throw new PgException("getBytes is only supported for bytea columns; column " + columnIndex
                    + " has type OID " + metadata.columnTypeOid(columnIndex));
        }
        ByteSlice slice = sliceOf(columnIndex - 1);
        if (slice == null) {
            return null;
        }
        // A text-format bytea arrives as PostgreSQL's hex literal (\x...) or octal escapes; decode
        // through the codec rather than returning the raw slice. The codec also copies out of the
        // transient payload (ADR-0005).
        return (byte[])
                codecFor(Oids.BYTEA).decode(slice, metadata.columnFormat(columnIndex), connection.codecContext());
    }

    @Override
    public @Nullable Object getObject(int columnIndex) {
        ByteSlice slice = sliceOf(columnIndex - 1);
        if (slice == null) {
            return null;
        }
        Codec<?> codec = codecFor(metadata.columnTypeOid(columnIndex));
        return codec.decode(slice, metadata.columnFormat(columnIndex), connection.codecContext());
    }

    @Override
    public <T> @Nullable T get(int columnIndex, Class<T> type) {
        ByteSlice slice = sliceOf(columnIndex - 1);
        if (slice == null) {
            return null;
        }
        // Decode through the column's own codec (resolved by type OID + wire format), then convert
        // to the requested Java type. Resolving by the requested type alone ignores the column's
        // actual type -- e.g. get(i, List.class) on a text[] column must not pick the bool[] codec.
        Object value = codecFor(metadata.columnTypeOid(columnIndex))
                .decode(slice, metadata.columnFormat(columnIndex), connection.codecContext());
        if (type.isInstance(value)) {
            return type.cast(value);
        }
        // Fall back to the built-in scalar conversions for a requested type the column does not
        // natively produce, routing through the format-aware getters.
        Object converted;
        if (type == String.class) {
            converted = getString(columnIndex);
        } else if (type == byte[].class) {
            converted = getBytes(columnIndex);
        } else if (type == Integer.class) {
            converted = getInt(columnIndex);
        } else if (type == Long.class) {
            converted = getLong(columnIndex);
        } else if (type == Double.class) {
            converted = getDouble(columnIndex);
        } else if (type == Boolean.class) {
            converted = getBoolean(columnIndex);
        } else {
            throw new PgException("cannot convert column " + columnIndex + " (oid "
                    + metadata.columnTypeOid(columnIndex) + ") to " + type.getName());
        }
        return type.cast(converted);
    }

    /** Renders bytes as PostgreSQL's {@code \xNN...} hex literal (lowercase), matching text bytea. */
    private static String toHexLiteral(byte[] bytes) {
        StringBuilder sb = new StringBuilder(2 + bytes.length * 2).append("\\x");
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private int requireColumn(String columnName) {
        int index = metadata.indexOf(columnName);
        if (index < 0) {
            throw new PgException("no such column: " + columnName);
        }
        return index;
    }

    private static boolean isBinaryInteger(int typeOid) {
        return typeOid == Oids.INT2 || typeOid == Oids.INT4 || typeOid == Oids.INT8 || typeOid == Oids.OID;
    }

    /** Reads a binary integer column (int2/int4/int8/oid) as a long, straight from the payload. */
    private long binaryIntegerValue(int idx, int typeOid) {
        requireBinaryWidth(idx, typeOid == Oids.INT2 ? 2 : typeOid == Oids.INT8 ? 8 : 4);
        byte[] p = row().payload();
        int o = row().columnOffset(idx);
        return switch (typeOid) {
            case Oids.INT2 -> (short) BinaryNumbers.uint16(p, o);
            case Oids.INT4 -> BinaryNumbers.int32(p, o);
            case Oids.OID -> BinaryNumbers.int32(p, o) & 0xFFFF_FFFFL; // oid is an unsigned 32-bit value
            default -> BinaryNumbers.int64(p, o); // INT8
        };
    }

    /** Reads a binary float column (float4/float8) as a double, straight from the IEEE payload bytes. */
    private double binaryFloatValue(int idx, int typeOid) {
        requireBinaryWidth(idx, typeOid == Oids.FLOAT4 ? 4 : 8);
        byte[] p = row().payload();
        int o = row().columnOffset(idx);
        return typeOid == Oids.FLOAT4
                ? Float.intBitsToFloat(BinaryNumbers.int32(p, o))
                : Double.longBitsToDouble(BinaryNumbers.int64(p, o));
    }

    /**
     * The binary fast paths read fixed-width values straight from the shared row payload; with a
     * mismatched column length they would silently read the neighboring column's bytes (N1.21).
     */
    private void requireBinaryWidth(int idx, int expected) {
        int length = row().columnLength(idx);
        if (length != expected) {
            throw new PgException(
                    "binary column " + (idx + 1) + " value has " + length + " bytes, expected " + expected);
        }
    }

    private static int parseIntFromText(int columnIndex, String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new PgException("cannot convert column " + columnIndex + " to int: " + value, e);
        }
    }

    private static long parseLongFromText(int columnIndex, String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new PgException("cannot convert column " + columnIndex + " to long: " + value, e);
        }
    }

    private static double parseDoubleFromText(int columnIndex, String value) {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            throw new PgException("cannot convert column " + columnIndex + " to double: " + value, e);
        }
    }
}
