package org.postgresql.client.core;

import java.util.List;

/**
 * A protocol pipeline over one connection (ADR-0019, C11.4/N6.4): queue extended-protocol
 * statements without waiting for their results, place explicit {@link #sync()} error boundaries,
 * and read results strictly in queue order. Blocking and virtual-thread friendly; there are no
 * futures (ADR-0001).
 *
 * <pre>{@code
 * try (PgPipeline p = connection.pipeline()) {
 *     PgPipelineStatement a = p.queue("insert into t (v) values ($1)", List.of(1));
 *     PgPipelineStatement b = p.queue("select v from t");
 *     p.sync();                                  // error boundary; commits in autocommit
 *     a.results().summary();                     // results resolve in queue order
 *     try (PgResultStream rs = b.results()) {
 *         while (rs.next()) { ... }
 *     }
 * }
 * }</pre>
 *
 * <p><strong>Memory model: pipelined results are buffered, not streamed.</strong> Unlike every
 * other result in this driver (the pull-stream contract, ADR-0005), a pipelined statement's rows
 * are materialized client-side into its handle's buffer, without bound, as responses are drained.
 * This is the deliberate ADR-0019 tradeoff that avoids the pipelining write-write deadlock:
 * fetch-size/portal suspension is not available in pipeline mode (libpq mandates unlimited
 * Executes there too). A pipeline of large SELECTs therefore holds all their rows in memory;
 * pipeline row-count statements and small lookups, and run row-heavy SELECTs as ordinary
 * streamed queries -- or read results between sections to bound what accumulates.
 *
 * <p>Each {@link #sync()} closes a <em>section</em>: in autocommit the section is one implicit
 * transaction, and on a server error the failing statement's read throws while every later
 * statement in the same section reads as skipped (the server discards them until the Sync); later
 * sections are unaffected. Inside an explicit transaction Syncs do not commit; the first error
 * aborts the transaction and every later section fails with 25P02 until the caller rolls back.
 * Every unit runs on the unnamed portal -- the server executes messages strictly in order, so
 * nothing collides in flight (libpq does the same). By default each distinct SQL is prepared once as
 * a named statement and reused for the pipeline's lifetime (Closed at {@link #close()}), so
 * interleaved statements re-plan once, not per statement; under the {@code UNNAMED_ONLY} query mode
 * or with server-prepare disabled ({@code prepareThreshold = 0}) the pipeline instead runs on the
 * unnamed statement (reused within a section), keeping it transaction-pooler friendly.
 *
 * <p>The connection is busy for the pipeline's whole lifetime; {@link #close()} drains every
 * outstanding response and releases it. Writes are windowed under a byte budget sized to kernel
 * socket buffers ({@link PipelinedExchange#PIPELINE_WINDOW_BYTE_BUDGET}): filling the window
 * flushes it and reads every outstanding response into the queued handles' buffers (rows
 * detached), so the client never writes unboundedly while responses back up -- the pipelining
 * deadlock. A pipeline that queues a row-heavy SELECT and keeps writing past the budget therefore
 * buffers that result in memory; prefer reading results between sections for row-heavy workloads
 * (ADR-0019).
 *
 * <p>Out of scope in this version (ADR-0019): fetch-size/portal suspension (every Execute is
 * unlimited, as libpq mandates in pipeline mode), COPY, multi-statement SQL strings, public
 * prepared-statement handles, sharing the named statements with the connection's server-prepared
 * cache across pipelines (they are Closed at pipeline end), and LISTEN-dedicated connections.
 */
public interface PgPipeline extends AutoCloseable {

    /**
     * Queues one parameterized statement (unnamed Parse/Bind/Describe/Execute appended to the
     * outbound window; nothing waits for the server) and returns its handle. Consecutive statements
     * in the same section that share the SQL and type-OID profile skip the redundant Parse and
     * re-Bind the already-parsed unnamed statement, so a section of identical statements re-plans
     * once, not per statement. Parameters encode write-through at queue time; an encoding failure
     * rolls back only this statement's bytes, so the pipeline stays usable. Composite parameters
     * resolve from the per-database type cache only (the busy connection cannot run a catalog
     * query); an unresolved composite falls back to the record literal exactly like a single execute
     * on a busy connection (C10.9).
     */
    PgPipelineStatement queue(String sql, List<?> parameters);

    PgPipelineStatement queue(String sql);

    /**
     * Queues one statement bound over N parameter sets -- the bulk-bind form (ADR-0019): one
     * handle resolving to one update count per set, streamed with zero per-set allocation. Sets
     * whose declared type-OID profiles differ are split into consecutive runs, each parsed under
     * its own declared OIDs, exactly like {@link CoreConnection#executeBatch} (A9-F2). Rows are
     * discarded server-side ({@code Bind} declares no result columns) and row-returning sets fail
     * the unit. Composite parameters resolve strictly from the per-database type cache -- the busy
     * connection cannot run a catalog query -- so resolve composite types beforehand (for example
     * by running the statement once) or the queueing fails here, with nothing sent.
     *
     * <p>Commit boundaries are the caller's {@link #sync()} placement; unlike
     * {@code executeBatch}, no Sync is implied by the unit itself.
     */
    PgPipelineBatch queueBatch(String sql, List<Object[]> parameterSets);

    /**
     * Appends a Sync, closing the current section: the explicit error boundary, and in autocommit
     * the commit point for the section's implicit transaction. Like {@link #queue}, this only
     * buffers; the Sync reaches the server on the next flush (a full window, {@link #flush()}, a
     * handle read, or {@link #close()}).
     */
    void sync();

    /**
     * Writes everything queued to the server and reads every outstanding response into the queued
     * handles' buffers (rows detached and retained until their handle is read). Useful to overlap
     * server work with client-side work before the first {@code results()} call; reads and
     * {@link #close()} flush on their own, so calling this is never required for progress.
     */
    void flush();

    /**
     * Drains everything outstanding through the last flushed Sync's ReadyForQuery and throws any
     * commit-time error that arrived at that Sync boundary -- a {@code DEFERRABLE INITIALLY
     * DEFERRED} constraint firing at the implicit COMMIT, or a serialization failure raised by
     * COMMIT itself. A section's statements report their {@code CommandComplete} <em>before</em> the
     * Sync commits, so their reads look successful even when the COMMIT then rolls the section back;
     * a caller that needs the commit outcome (the JDBC window-atomic statement batch) calls this
     * after reading a section's statements to make the section truly atomic. The connection stays
     * usable whether or not this throws. No-op when nothing is outstanding.
     */
    void completeSection();

    @Override
    void close();
}
