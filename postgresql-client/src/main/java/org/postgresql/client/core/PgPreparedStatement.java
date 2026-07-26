package org.postgresql.client.core;

import java.util.List;

/**
 * A named server-prepared statement (ADR-0012): parsed and described once, then bound and executed
 * without re-parsing. {@link #close()} deallocates the server statement.
 *
 * <p>Obtain one from {@link PgConnection#prepare(String)}. Single-threaded per use, like the
 * connection that owns it (ADR-0005), and subject to the same connection-busy contract: an execute
 * returns an open {@link PgResultStream} and the connection is busy until it is drained or closed.
 *
 * <p>This is the interface ADR-0020 section 6 requires for a behavioral type; the implementation
 * ({@code CorePreparedStatement}) is Internal. A caller holding the interface can invoke the
 * contract and nothing else -- a concrete class would expose every public member it has and every
 * one it later gains.
 */
public interface PgPreparedStatement extends AutoCloseable {

    /** The SQL text this statement was prepared from. */
    String sql();

    /** The parameter type OIDs the server inferred, in parameter order. */
    int[] parameterTypeOids();

    /** The result column metadata, available before the statement is ever executed. */
    RowMetadata resultMetadata();

    /** Binds parameters and runs the statement, fetching the whole result at once. */
    PgResultStream execute(List<Object> parameters);

    /**
     * Binds parameters and runs the statement, fetching rows in batches of {@code fetchSize}
     * ({@code 0} fetches the whole result). A positive fetch size keeps result-set memory bounded and
     * generally needs an open transaction, so the portal survives between batches (ADR-0005).
     */
    PgResultStream execute(List<Object> parameters, int fetchSize);

    /** Whether {@link #close()} has already deallocated this statement. */
    boolean isClosed();

    /** Deallocates the server-side statement; idempotent. */
    @Override
    void close();
}
