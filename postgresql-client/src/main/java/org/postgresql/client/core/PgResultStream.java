package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A pull-based, forward-only cursor over a query result (ADR-0005). The fundamental
 * result primitive; the callback/aggregate adapters below are layered on top of it.
 *
 * <pre>{@code
 * try (PgResultStream rs = connection.execute(sql)) {
 *     while (rs.next()) {
 *         Row row = rs.currentRow();   // transient: valid only until the next next()
 *     }
 * }
 * }</pre>
 *
 * <p>{@link #next()} reads exactly enough off the wire to produce the next row; the
 * full result set is never buffered. The {@link Row} from {@link #currentRow()} is
 * transient and may reuse backing buffers, so consumers that retain data copy it out.
 *
 * <p>When the result is fully consumed (the {@link #next()} that returns {@code false}),
 * the connection is released automatically and is immediately reusable (ADR-0005). If you
 * stop reading early, call {@link #close()} to drain the remainder and release the
 * connection; {@code try}-with-resources is the recommended idiom and is safe in both
 * cases (close is idempotent). The aggregate adapters below always close the stream.
 */
public interface PgResultStream extends AutoCloseable {

    /** Advances to the next row, returning {@code false} when the result is exhausted. */
    boolean next();

    /**
     * Advances to the next result of a multi-statement execution, returning {@code false} when
     * there are none left. {@code SELECT 1; SELECT 2} is one execution with two results: the stream
     * starts on the first, and this moves it to the second, replacing {@link #metadata()},
     * {@link #summary()} and the row cursor.
     *
     * <p>Any rows left unread in the current result are discarded, the way {@link #close()} discards
     * them. When this returns {@code false} the execution is over and the connection is released,
     * so a caller looping on it need not also close the stream -- though closing is still correct
     * and is what a caller who stops early must do.
     *
     * <p>Results that carry a single result by construction -- an extended-protocol execute, a
     * pipelined statement -- always report {@code false}.
     */
    default boolean nextResult() {
        return false;
    }

    /** The current row; valid only until the following {@link #next()} call. */
    Row currentRow();

    /** Column metadata for the current result, or an empty descriptor for non-row results. */
    RowMetadata metadata();

    /**
     * The command summary (tag, affected rows). Available once the current result is
     * fully consumed; for non-row commands it is available immediately.
     */
    @Nullable
    ResultSummary summary();

    /** Drains/discards remaining rows and frees the result, releasing the connection. */
    @Override
    void close();

    // -- Adapters built on the cursor (ADR-0005). Each consumes and closes the stream. --

    /** Invokes {@code consumer} for every remaining row, then closes the stream. */
    default void forEach(RowConsumer consumer) {
        try (this) {
            while (next()) {
                consumer.accept(currentRow());
            }
        }
    }

    /** Maps every remaining row to a value and collects them into a list, then closes the stream. */
    default <T> List<T> map(RowMapper<T> mapper) {
        List<T> values = new ArrayList<>();
        try (this) {
            while (next()) {
                values.add(mapper.map(currentRow()));
            }
        }
        return values;
    }

    /** Counts the remaining rows, then closes the stream. */
    default long count() {
        long count = 0;
        try (this) {
            while (next()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Maps the single result row, requiring exactly one. Throws if the result is empty or has
     * more than one row. Closes the stream.
     */
    default <T> T one(RowMapper<T> mapper) {
        try (this) {
            if (!next()) {
                throw new PgException("expected exactly one row but the result was empty");
            }
            T value = mapper.map(currentRow());
            if (next()) {
                throw new PgException("expected exactly one row but the result had more than one");
            }
            return value;
        }
    }

    /**
     * Maps the single result row if present, allowing zero or one. Throws if the result has more
     * than one row. Closes the stream.
     */
    default <T> Optional<T> atMostOne(RowMapper<T> mapper) {
        try (this) {
            if (!next()) {
                return Optional.empty();
            }
            T value = mapper.map(currentRow());
            if (next()) {
                throw new PgException("expected at most one row but the result had more than one");
            }
            return Optional.ofNullable(value);
        }
    }
}
