package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;

/**
 * A single result row, accessed by 1-based column index or by column name.
 *
 * <p>A row is transient (ADR-0005): it is valid only until the next
 * {@link PgResultStream#next()} and may reuse backing buffers. Typed getters that can
 * be SQL NULL return boxed types and yield {@code null} for NULL; {@link #isNull(int)}
 * distinguishes NULL from a zero/false value.
 *
 * <p>This is an interface-only skeleton (ADR-0006); the full typed-getter set is
 * fleshed out with the value codecs (Phase 10).
 */
public interface Row {

    int columnCount();

    /** The 1-based index of a column by name, or -1 if there is no such column. */
    int indexOf(String columnName);

    boolean isNull(int columnIndex);

    @Nullable
    String getString(int columnIndex);

    @Nullable
    String getString(String columnName);

    @Nullable
    Boolean getBoolean(int columnIndex);

    @Nullable
    Integer getInt(int columnIndex);

    @Nullable
    Long getLong(int columnIndex);

    @Nullable
    Double getDouble(int columnIndex);

    /**
     * The column value as a primitive {@code int}, returning {@code 0} for SQL NULL. Pair with
     * {@link #isNull(int)} to distinguish NULL from a real zero. Unlike {@link #getInt(int)} this
     * never boxes, so a caller reading many integer columns (such as the JDBC {@code getInt}) avoids
     * an {@link Integer} allocation per value.
     */
    int getIntPrimitive(int columnIndex);

    /** The column value as a primitive {@code long}, returning {@code 0} for SQL NULL (see {@link #getIntPrimitive}). */
    long getLongPrimitive(int columnIndex);

    /** The column value as a primitive {@code double}, returning {@code 0} for SQL NULL (see {@link #getIntPrimitive}). */
    double getDoublePrimitive(int columnIndex);

    /** The column value as a primitive {@code boolean}, returning {@code false} for SQL NULL (see {@link #getIntPrimitive}). */
    boolean getBooleanPrimitive(int columnIndex);

    byte @Nullable [] getBytes(int columnIndex);

    /** The column value as the driver's natural Java type for its PostgreSQL type. */
    @Nullable
    Object getObject(int columnIndex);

    /** The column value coerced to {@code type}. */
    <T> @Nullable T get(int columnIndex, Class<T> type);
}
