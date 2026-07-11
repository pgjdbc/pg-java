# ADR-0019: General pipelining API

Status: Accepted

## Context

The extended query protocol does not require the client to wait for one
statement's results before sending the next: the server processes messages in
order, an error makes it discard incoming messages until the next `Sync`, and
each `Sync` answers with `ReadyForQuery` (in autocommit, committing the implicit
transaction covering the section since the previous `Sync`). Pipelining N
statements therefore costs ~1 network round trip instead of N.

The batch half of this landed as `CoreConnection.executeBatch` (N5.2): one
statement, many parameter sets, windowed `Bind`/`Execute` runs, one `Sync` per
window, chunk-atomic error semantics via `PgBatchException`. The general half
(C11.4 remainder, N6.4) -- queueing arbitrary, possibly row-returning
statements and reading their results in order, as libpq pipeline mode does --
had no API. The plain JDBC `Statement.executeBatch` (heterogeneous SQL) ran a
sequential one-round-trip-per-entry loop because the batch primitive
structurally cannot cover it.

Constraints: the blocking, virtual-thread I/O model (ADR-0001) rules out a
futures/reactive surface; results must stay pull-first streams (ADR-0005);
exceptions stay unchecked (ADR-0007); the prepared-statement batch fast lane
must not gain per-row allocation (N5.7); and a pipeline that writes blindly
while the server streams rows back can deadlock once both TCP buffers fill,
so flow control is a correctness concern, not tuning.

## Decision

One internal engine, two facades: the windowed pipelining machinery is
extracted from `executeBatch` into a package-private `PipelinedExchange`
(window byte/count budgeting over `WireChannel.beginSend/append/pendingBytes/
flush`, deferred `Sync`, drain-to-`ReadyForQuery` with first-error-wins), and
both the existing batch path and a new public `PgPipeline` are thin facades
over it.

```
try (PgPipeline p = connection.pipeline()) {
    PgPipelineStatement a = p.queue("insert into t (v) values ($1)", List.of(1));
    PgPipelineStatement b = p.queue("select v from t");
    p.sync();                                  // explicit error boundary
    a.results().summary();                     // results strictly in queue order
    try (PgResultStream rs = b.results()) { ... }
}
```

- `Sync` placement is the public error-boundary primitive. Each `sync()`
  closes a section: in autocommit the section is one implicit transaction; on
  a server error the failing handle's read throws the mapped error, later
  handles in the same section throw a "skipped" `PgException` carrying the
  section's first error as cause, and later sections are unaffected. Reading
  past an error before any `Sync` was sent injects a recovery `Sync` (the
  deferred-Sync precedent from the fetch-size path).
- Handles are strict FIFO: reading handle k first auto-completes earlier
  unread handles (drain-and-discard, matching `PgResultStream.close()`
  semantics); a consumed handle cannot be re-read; `close()` discards the
  unflushed tail, drains everything flushed, and releases the connection
  exactly once (idempotent).
- Every unit uses the unnamed statement and portal: the server executes
  messages sequentially, so `Parse("")` never collides in flight (libpq does
  the same). No named-statement counter, compatible with
  `QueryMode.UNNAMED_ONLY`; `QueryMode.SIMPLE` rejects `pipeline()` (there is
  no extended protocol to pipeline).
- Flow control: the pipeline window byte budget is 64 KiB, unlike the batch's
  8 MiB. The batch budget is safe only because batch responses are row-free
  (`BindComplete`/`CommandComplete`); a pipelined `SELECT` streams `DataRow`s
  immediately, so the blind write must fit in kernel socket buffers. At most
  one window's responses may be un-drained: filling a window appends `Flush`,
  flushes the socket, and read-ahead drains flushed units' responses into
  their handles (`DataRow.detach()` per buffered row; a single unit larger
  than the budget drains all outstanding responses before it is written).
- Bulk-bind form: `queueBatch(sql, parameterSets)` returns one handle whose
  `counts()` yields a `long[]` (prefix-counted `PgBatchException` on failure),
  splitting type-profile runs exactly as the batch does (A9-F2) with zero
  per-set allocation -- the batch shape stays expressible on the public API
  without per-row handles, and the prepared-statement batch facade itself is
  not rebased onto public handles (N5.7).
- The connection is busy for the pipeline's lifetime; `busy` is set at open
  (also protecting the shared outbound encoder buffer), the last observed
  `ReadyForQuery` supplies the transaction status, and `onQueryComplete` fires
  once at close. Queue-time encode failures roll back only that unit's bytes
  via a new outbound truncate-to-mark. Query timeouts arm around each internal
  blocking drain, not user think-time between reads.
- First consumer: JDBC plain `Statement.executeBatch` queues entries with one
  `sync()` per window (window-atomic): a failing window rolls back entirely,
  `BatchUpdateException.getUpdateCounts()` reports only prior fully-committed
  windows -- consistent with the prepared-statement batch's chunk-atomic
  contract and one commit (WAL flush) per window instead of per entry.
  Entries containing multiple statements fall back to the legacy sequential
  loop (extended `Parse` rejects multi-statement strings).
- Out of scope for this ADR's version: fetch-size/`PortalSuspended` inside a
  pipeline (every `Execute` is unlimited, as libpq mandates), COPY, the
  statement cache and `CorePreparedStatement` handles, LISTEN-dedicated
  connections, and per-section autosave. N5.9 (named-statement reuse across
  batch calls) proceeds independently on the batch facade.

## Consequences

- Heterogeneous statement workloads drop from N round trips to
  `ceil(N/window)`; the JDBC plain-statement batch inherits this, closing the
  parity gap with pgjdbc's chunked batches. Measured (loopback, PG 17,
  512 heterogeneous entries, best of 20): the old per-entry loop 857 ms, the
  pipelined batch 25 ms, pgjdbc 42.7.13 at 22 ms. On the failure contract,
  pgjdbc observably runs the same duplicate-key statement batch as one
  implicit transaction -- count(*) is 0 afterward, matching this window-atomic
  design's data outcome -- and differs only in report shape (an N-length
  all-EXECUTE_FAILED array where this driver reports the empty committed
  prefix; both are JDBC-sanctioned forms).
- The JDBC plain-statement batch failure contract changes observably: the old
  loop committed each entry and stopped at the first failure (exact prefix
  counts); window-atomic rolls back the failing window including its
  pre-failure entries, and the window boundary is an internal knob. This
  matches the prepared batch's existing, documented behavior; the integration
  test pinning the old contract is updated deliberately.
- Read-ahead buffers row data in memory when the writer runs far ahead of the
  reader on row-returning statements (bounded per window, but cumulative
  across unread handles); row-heavy pipelines should read between sections.
  Size limits (ADR-0008) apply to buffered rows as to live ones.
- A second result-stream implementation (`PipelineResultStream`) duplicates
  cursor mechanics from `PullResultStream`, whose end-of-statement semantics
  (drain to `ReadyForQuery`, release connection) are wrong mid-pipeline;
  consolidation is a noted follow-up.
- Sections are implicit transactions only in autocommit; inside an explicit
  transaction the first error aborts it and every later section fails with
  25P02 until rollback -- documented rather than papered over.
