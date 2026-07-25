package org.postgresql.client.core;

/**
 * Maps one result row to a value in the cursor adapters ({@link PgResultStream#map},
 * {@link PgResultStream#one}, etc.). The {@link Row} is transient and valid only for the
 * duration of the call (ADR-0005), so the mapper must read out the values it needs.
 *
 * @param <T> the mapped value type
 */
@FunctionalInterface
public interface RowMapper<T> {

    T map(Row row);
}
