package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;

/**
 * A {@link Row} that fails loudly when it is read after the cursor moved on (N7.3). A transient row
 * is valid only until the next {@code next()} (ADR-0005), and the driver hands out the <em>same</em>
 * object each time -- so a caller that keeps the reference and reads it later silently sees a
 * different row's values rather than getting an error. That is the worst shape a bug can take: it
 * stays invisible right up until the two rows' contents happen to differ.
 *
 * <p>Wrapping every row costs an allocation per row on the hot path, so this is opt-in via
 * {@link RowExposure#LIFETIME_CHECKS}. The wrapper captures the row's generation when it is handed
 * out and compares on every access.
 */
final class CheckedRow implements Row {

    private final SimpleRow row;
    private final int epoch;

    CheckedRow(SimpleRow row) {
        this.row = row;
        this.epoch = row.epoch();
    }

    /**
     * The underlying transient row, checked. Package-private so an internal caller that needs the
     * row's raw bytes ({@link BufferedResultStream}) can reach them without defeating the check.
     */
    SimpleRow live() {
        int now = row.epoch();
        if (now != epoch) {
            throw new IllegalStateException("this Row was read after the cursor advanced: it was handed out for row "
                    + epoch + " and the stream is now on row " + now + ". A row is valid only until the next next(), "
                    + "and the driver reuses one row object per result, so these values belong to a different row. "
                    + "Copy out what you need before advancing.");
        }
        return row;
    }

    @Override
    public int columnCount() {
        return live().columnCount();
    }

    @Override
    public int indexOf(String columnName) {
        return live().indexOf(columnName);
    }

    @Override
    public boolean isNull(int columnIndex) {
        return live().isNull(columnIndex);
    }

    @Override
    public @Nullable String getString(int columnIndex) {
        return live().getString(columnIndex);
    }

    @Override
    public @Nullable String getString(String columnName) {
        return live().getString(columnName);
    }

    @Override
    public @Nullable Boolean getBoolean(int columnIndex) {
        return live().getBoolean(columnIndex);
    }

    @Override
    public @Nullable Integer getInt(int columnIndex) {
        return live().getInt(columnIndex);
    }

    @Override
    public @Nullable Long getLong(int columnIndex) {
        return live().getLong(columnIndex);
    }

    @Override
    public @Nullable Double getDouble(int columnIndex) {
        return live().getDouble(columnIndex);
    }

    @Override
    public int getIntPrimitive(int columnIndex) {
        return live().getIntPrimitive(columnIndex);
    }

    @Override
    public long getLongPrimitive(int columnIndex) {
        return live().getLongPrimitive(columnIndex);
    }

    @Override
    public double getDoublePrimitive(int columnIndex) {
        return live().getDoublePrimitive(columnIndex);
    }

    @Override
    public boolean getBooleanPrimitive(int columnIndex) {
        return live().getBooleanPrimitive(columnIndex);
    }

    @Override
    public byte @Nullable [] getBytes(int columnIndex) {
        return live().getBytes(columnIndex);
    }

    @Override
    public @Nullable Object getObject(int columnIndex) {
        return live().getObject(columnIndex);
    }

    @Override
    public <T> @Nullable T get(int columnIndex, Class<T> type) {
        return live().get(columnIndex, type);
    }
}
