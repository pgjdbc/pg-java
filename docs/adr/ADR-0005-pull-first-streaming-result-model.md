# ADR-0005: Pull-first streaming result model

Status: Accepted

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
