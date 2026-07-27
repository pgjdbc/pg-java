# ADR-0005: Pull-first streaming result model

Status: Accepted (amended 2026-07-16; see Amendments)

## Context

Result handling is the most performance- and memory-sensitive part of a driver.
Buffering whole result sets (or running a background reader thread) wastes memory
and complicates backpressure. The model also has to map cleanly onto both JDBC
`ResultSet.next()` and extended-query portals.

## Decision

The lowest-level query primitive is a pull-based cursor; callbacks and aggregates
are adapters on top.

```
PgResultStream rs = connection.execute(sql, params);
while (rs.next()) {
    Row row = rs.currentRow();   // transient: valid until the next next()
}
rs.close();   // or auto-closed when fully drained
```

- `next()` advances by reading exactly enough off the wire to produce the next
  row; the full result set is never buffered. The `Row` is transient (may reuse
  backing buffers) and is valid only until the following `next()`; consumers that
  retain data copy it out.
- This maps directly onto JDBC `ResultSet.next()` (no background reader, no
  whole-result buffering) and onto extended-query portals (a portal is a
  ready-to-execute statement that `Execute` can fetch from in bounded batches).
- Connection-busy contract: while a result stream is open the connection is busy;
  the application must drain or `close()` it before issuing the next query.
  `close()` drains/discards remaining rows (or closes the portal) and restores the
  connection to a clean, reusable state.
- Adapters built on the cursor: `forEach(RowConsumer)`, `map`, `collect` to
  `List`, exactly-one / at-most-one, `count`. They copy row data out as needed.
  No adapter introduces a second read path.

## Consequences

- Memory use is bounded by row size, not result-set size.
- Per-row lifetime is explicit: retaining data requires an intentional copy.
- Scope boundary (large rows vs large result sets): the cursor solves large
  result sets (many rows). A single enormous value (one multi-hundred-MB column)
  is still materialized by its codec; pre-read size limits (ADR-0008) decide
  whether to read it at all. LOB-style single-value streaming is an open question.

## Amendments

- **JDBC materializes by default (2026-07-09/10).** The core primitive is
  unchanged, but the JDBC layer's default result set (fetchSize = 0,
  forward-only) MATERIALIZES the whole result at execute time as raw row bytes
  with per-getter lazy decode, matching pgjdbc's default behavior: statements
  interleave on one connection and results survive the statement. The original
  "maps directly onto JDBC ResultSet.next() with no whole-result buffering"
  claim above therefore describes the core stream and the JDBC cursor mode
  only: `fetchSize > 0` outside autocommit streams through a portal (pgjdbc's
  cursor-mode rule), and transaction boundaries close open streaming cursors.
  Memory for a default JDBC result set is bounded by result-set size, not row
  size; the core API keeps the streaming bound.
- **A cycle can carry several results (N3.8, 2026-07-27).** A simple query runs
  every statement in the string, so one execution can produce more than one
  result. A result now ends by reading the message that follows it: a
  `ReadyForQuery` releases the connection exactly as before -- including the
  zero-row auto-release above -- while a further result head is held for
  `PgResultStream.nextResult()`, and the connection stays busy until the caller
  moves past the last result or closes the stream. The read costs no extra round
  trip, since the server sends every result before the `ReadyForQuery` the drain
  would have consumed anyway. Only the simple protocol reads ahead: an
  extended-protocol `Execute` yields one result, and in fetch-size mode its
  `Sync` is deferred. JDBC buffers the whole execution at execute time (the
  materialize amendment above), so `getMoreResults` walks the results with the
  connection already idle.
- **`close()` surfaces a trailing error (analysis-004 F1).** A mid-stream
  server error surfaces on `next()` while the consumer is still reading; a
  pending error captured while `close()` drains is thrown by `close()` after
  the connection is released. Errors are never silently discarded, refining
  the "drains/discards remaining rows" wording above (which remains true of
  rows).
