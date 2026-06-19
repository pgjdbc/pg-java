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
