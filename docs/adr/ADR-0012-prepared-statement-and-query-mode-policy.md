# ADR-0012: Prepared statement and query-mode policy

Status: Accepted

## Context

Server-prepared statements improve performance but create session state that
breaks under transaction poolers and must be re-prepared after certain DDL. The
driver needs knobs for query mode and prepare-threshold, plus a cache with correct
keying and failure handling.

## Decision

A query-mode knob, a prepare-threshold with an unnamed fast path, and a
search_path-sensitive LRU cache with transparent re-prepare.

- Query mode knob (preferQueryMode-style): simple, extended,
  extended-for-prepared-only, or unnamed-only. Affects performance and pooler
  compatibility.
- prepareThreshold: do not server-prepare on first use; promote to a named server
  statement after N executions. Provide an unnamed-statement fast path and a fully
  disable-cache mode.
- Cache: per-connection LRU keyed by SQL + parameter types and search_path
  sensitivity (same SQL under a different `search_path` resolves different
  objects); memory budget by SQL text + metadata size; deallocation on eviction.
- Failure semantics: transparent re-prepare on "cached plan must not change result
  type" (0A000) after DDL; result-shape change handling.

## Consequences

- Performance (prepared reuse) and pooler compatibility (unnamed/simple modes) are
  both reachable via explicit configuration.
- The cache key avoids the classic `search_path` aliasing bug.
- DDL-induced plan invalidation is handled transparently rather than surfacing as
  an error to the caller.

## Amendments

- **The statement cache is count-bounded, not byte-bounded (2026-07-28, audit).**
  "Memory budget by SQL text + metadata size" above was not built. The cache is a
  per-connection LRU bounded by entry count (`preparedStatementCacheQueries`),
  keyed by SQL, parameter types and `search_path`, deallocating on eviction as
  described. What is missing is only the second bound: a cache of many very large
  SQL texts is bounded by entry count, not by the bytes those entries hold.

  Left as it is for now. A byte budget needs a size estimate per entry that is
  honest about what is actually retained (the SQL string, the parameter-type
  array, the result metadata) and a second eviction trigger, and no measurement
  yet says the count bound is the one that fails first -- pgjdbc bounds by count
  alone and has not needed more. Recorded here so the ADR stops describing a
  budget the code does not have.
