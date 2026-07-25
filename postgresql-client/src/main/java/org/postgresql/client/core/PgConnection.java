package org.postgresql.client.core;

import java.time.Duration;
import java.util.List;

/**
 * A single PostgreSQL connection and the primary entry point of the native API.
 *
 * <p>A connection is single-threaded per logical use: the application must not share
 * one across threads concurrently (there is no built-in pool). It may be carried by a
 * virtual thread (ADR-0001).
 *
 * <p><b>Connection-busy contract (ADR-0005):</b> {@code execute} returns an open
 * {@link PgResultStream} and the connection is busy until that stream is drained or
 * {@link PgResultStream#close() closed}; the next {@code execute} must wait until then.
 *
 * <p>Methods signal failure by throwing the unchecked {@code PgException} hierarchy
 * (ADR-0007); they are not declared here because the exceptions are unchecked.
 *
 * <p>This is an interface-only skeleton (ADR-0006); the surface is reviewed after the
 * simple-query path (Phase 9) and the extended path (Phase 11).
 */
public interface PgConnection extends AutoCloseable {

    /** Runs one or more statements via the simple query protocol. */
    PgResultStream execute(String sql);

    /** Runs a parameterized statement via the extended query protocol. */
    PgResultStream execute(String sql, List<?> parameters);

    /** Begins an explicit transaction (no effect on the wire until the next statement). */
    void begin();

    /** Commits the current transaction. */
    void commit();

    /** Rolls back the current transaction. */
    void rollback();

    boolean isAutoCommit();

    void setAutoCommit(boolean autoCommit);

    /** Tests whether the connection is still usable, bounded by {@code timeout}. */
    boolean isValid(Duration timeout);

    /** Whether this connection has not been closed. */
    boolean isOpen();

    @Override
    void close();
}
