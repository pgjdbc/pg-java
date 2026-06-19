package com.jackdb.pgjava.core;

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

    String getString(int columnIndex);

    String getString(String columnName);

    Boolean getBoolean(int columnIndex);

    Integer getInt(int columnIndex);

    Long getLong(int columnIndex);

    Double getDouble(int columnIndex);

    byte[] getBytes(int columnIndex);

    /** The column value as the driver's natural Java type for its PostgreSQL type. */
    Object getObject(int columnIndex);

    /** The column value coerced to {@code type}. */
    <T> T get(int columnIndex, Class<T> type);
}
