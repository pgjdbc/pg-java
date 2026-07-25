package org.postgresql.client.core;

/**
 * Consumes one result row inside {@link PgResultStream#forEach(RowConsumer)}. The {@link Row}
 * is transient and valid only for the duration of the call (ADR-0005); copy out anything that
 * must outlive it.
 */
@FunctionalInterface
public interface RowConsumer {

    void accept(Row row);
}
