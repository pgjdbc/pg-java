# Benchmark: pg-java vs pgjdbc (run 003) -- batch pipelining

Focused re-run after implementing **`executeBatch` pipelining (N5.2)**. Runs 001/002 found
pg-java ~11x slower than pgjdbc on default (non-rewritten) batches because `executeBatch` did
one round-trip per row. It now parses the statement once and streams Bind/Execute in windows
terminated by a single Sync (`ceil(N/window)` round-trips).

Date: 2026-07-06. Same method as prior runs: `pg-java-bench`, one shared benchmark-tuned
`postgres:16` in Docker, `--threads 4 --duration 5s --warmup 2s --rows 50000 --batch-size 100`,
closed-loop, single measured phase. Sub-5% deltas are noise.

## batch-insert (ops/sec, higher is better)

| Config | before (run 001/002) | after pipelining (run 003) | pgjdbc-42.7.4 |
| --- | --: | --: | --: |
| default (no rewrite) | 44,220 | **412,735** | 489,490 |
| with the array rewrite | 849,708 (native) | 685,333 (native) | 858,976 |

- **Default batch: 44K -> 413K ops/sec, a 9.4x speedup.** pg-java is now **84% of pgjdbc**
  (489K) on the default batch path, up from ~9% -- from 11x behind to within ~16%.
- The array-rewrite path is unchanged in kind (it runs before the pipelined path) and remains
  the fastest option when it applies (single-row INSERT).
- **bytes/op** on batch-insert: pg-java ~2,082 (default) / ~1,610 (rewrite) vs pgjdbc ~574 --
  the allocation gap (N5.7) is unchanged and is now the main remaining batch difference.

## Why the remaining ~16% on default batch

pg-java parses a fresh named statement (and closes it) on **every** `executeBatch` call, while
pgjdbc caches the prepared statement across calls and only re-parses once. So pg-java pays a
Parse + Close round-trip per batch that pgjdbc amortizes. Reusing a cached prepared statement
across `executeBatch` calls (integrating the pipelined primitive with the statement cache)
should close most of the gap -- a good follow-up. The allocation gap (bytes/op) is the other
contributor and is tracked under N5.7.

## Correctness (verified against a real server)

`JdbcBatchIT` (8 tests, Testcontainers): a 400-row batch spanning windows reports every count;
a cross-window duplicate-key failure commits the prior windows, reports exactly the committed
prefix counts, and leaves the connection usable; a single-window failure rolls back atomically
(chunk-atomic implicit transaction per window); and a 100 x 100 KiB wide-row batch chunks by
the byte budget with no deadlock. The core primitive is additionally pinned by
`CoreConnectionBatchTest` over a mock server (window/Sync counts and the error boundary).

## Semantics note

Each pipelined window is an implicit transaction, so a mid-batch failure rolls back its whole
window (chunk-atomic) rather than leaving the pre-error rows of that window committed. Earlier
fully-committed windows persist and their counts are reported. This matches pgjdbc's chunked
pipelining and is a deliberate, documented change from the old per-row-commit behavior.

## What is next (from docs/plans/performance.md)

1. Reuse a cached prepared statement across `executeBatch` calls (close the Parse-per-batch gap).
2. Allocation reduction (N5.7): the 3-7x bytes/op gap on point queries/writes, including batch.
3. General `executeBatch` pipelining already covers non-INSERT batches (UPDATE/DELETE) that the
   array-rewrite cannot; re-measure those.
