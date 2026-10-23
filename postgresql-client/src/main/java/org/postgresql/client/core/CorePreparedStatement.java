package org.postgresql.client.core;

import java.util.List;

/**
 * The {@link PgPreparedStatement} implementation (ADR-0012, ADR-0020 section 6). Created by
 * {@link CoreConnection#prepare(String)}, which parses the statement once and describes it to
 * capture the parameter type OIDs and the result column metadata; {@link #execute} then binds
 * parameters and runs the statement without re-parsing.
 *
 * <p>Internal: callers hold {@link PgPreparedStatement}. The package-private members below
 * ({@link #name()}, {@link #executeMetadata()}, {@link #resultFormatCodes()}) are exactly why --
 * they are the connection's business, not a consumer's, and an exported concrete class could not
 * keep that distinction.
 *
 * <p>Single-threaded per use, like the connection (ADR-0005).
 */
final class CorePreparedStatement implements PgPreparedStatement {

    private final CoreConnection connection;
    private final String name;
    private final String sql;
    private final int[] parameterTypeOids;
    private final RowMetadata resultMetadata;
    private final RowMetadata executeMetadata;
    private final boolean returnsRows;
    private final int[] resultFormatCodes;
    private boolean closed;

    CorePreparedStatement(
            CoreConnection connection,
            String name,
            String sql,
            int[] parameterTypeOids,
            RowMetadata resultMetadata,
            boolean returnsRows,
            int[] resultFormatCodes) {
        this.connection = connection;
        this.name = name;
        this.sql = sql;
        this.parameterTypeOids = parameterTypeOids;
        this.resultMetadata = resultMetadata;
        this.returnsRows = returnsRows;
        this.resultFormatCodes = resultFormatCodes;
        // The execute path skips the portal Describe (task 1), so precompute the metadata a Bind with
        // these result formats would yield: the prepare-time (statement Describe) columns adjusted to
        // the formats actually requested, so binary columns decode correctly without a RowDescription.
        this.executeMetadata = SimpleRowMetadata.withResultFormats(resultMetadata, resultFormatCodes);
    }

    /** The SQL text this statement was prepared from. */
    @Override
    public String sql() {
        return sql;
    }

    /** The parameter type OIDs the server inferred (ParameterMetaData). */
    @Override
    public int[] parameterTypeOids() {
        return parameterTypeOids.clone();
    }

    /** The result column metadata (ResultSetMetaData), available before execution. */
    @Override
    public RowMetadata resultMetadata() {
        return resultMetadata;
    }

    /**
     * The metadata to seed an execute with when the portal {@code Describe} is skipped (task 1):
     * {@link #resultMetadata()} adjusted to the result formats this statement's {@code Bind} requests.
     * Returned by reference for the hot path; it is immutable and never mutated.
     */
    RowMetadata executeMetadata() {
        return executeMetadata;
    }

    /**
     * Whether the statement Describe answered with a RowDescription rather than NoData: the execute
     * then has a row phase even when it declares no columns ({@code SELECT FROM t}), which the column
     * count alone cannot tell apart from a command.
     */
    boolean returnsRows() {
        return returnsRows;
    }

    /**
     * The {@code Bind} result-format codes for this statement, computed once at prepare time from the
     * (fixed) result column type OIDs and codec policy. Returned by reference for the execute hot
     * path; it is only read (never mutated) when encoding the {@code Bind}.
     */
    int[] resultFormatCodes() {
        return resultFormatCodes;
    }

    /** Binds parameters and runs the statement, fetching the whole result at once. */
    @Override
    public PgResultStream execute(List<Object> parameters) {
        return execute(parameters, 0);
    }

    /** Binds parameters and runs the statement, fetching rows in batches of {@code fetchSize}. */
    @Override
    public PgResultStream execute(List<Object> parameters, int fetchSize) {
        if (closed) {
            throw new PgException("prepared statement is closed");
        }
        return connection.executePrepared(this, parameters, fetchSize);
    }

    String name() {
        return name;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        connection.deallocate(this);
    }
}
