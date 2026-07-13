# Benchmark: pg-java vs pgjdbc (run 011) -- multi-values rewrite SQL caching (null result)

The run that measures the multi-values batch-rewrite **chunk-SQL caching** (`8a18b0c`, N5.7): the
`reWriteBatchedInserts` path rebuilt each chunk's `VALUES` statement (a `StringBuilder` over
`prefix + N tuples`) and re-ran `SqlParser` on it on every `executeBatch` flush; it now builds and
parses the statement once per distinct chunk row count (a small set, since row counts are powers of
two) and reuses it.

Date: 2026-07-13. Method: `scripts/benchmark.sh`, closed-loop, `--threads 4`, `--rows 50000`,
against PostgreSQL 16.6 (Debian, Docker), JVM 21.0.11. pgjdbc is **42.7.13**; pg-java native + compat
are the local build (`driver-version=0.1`). Median across repeats; within-run native/pgjdbc ratios
only (absolute ops/sec are not comparable across runs).

## Headline: no measurable macro change on the rewrite leg

The target was `batch-insert` **rewrite**, at 95% of pgjdbc in run 010. It did not move:

| batch-insert rewrite (native) | run 010 | **run 011** |
| --- | --: | --: |
| ops/sec (median) | 671,445 | 671,739 |
| vs pgjdbc | 95% | 96% |

**The native throughput is flat (+0.04%)**; the 1-point ratio change is pgjdbc running a hair slower
this run (706,221 -> 697,974 ops/sec), not pg-java running faster. The chunk-SQL caching removed real
per-flush work -- for a 100-row batch, three multi-row `INSERT`s of up to ~190 placeholders were
rebuilt and re-parsed each flush -- but that work is **not the dominant cost** on the rewrite path
(binding ~190 parameters and the server-side execution dominate), and the saving is **below the
macro bench's 3-5% noise floor**. This is exactly the case `docs/plans/performance.md` flags: a
single per-call optimization needs the **JMH micro-harness (N5.1, still unbuilt)** to be seen; the
macro bench cannot resolve it.

The change is retained -- it deterministically removes redundant CPU and allocation on the rewrite
path with no downside, and it is validated end-to-end (`BatchMultiValuesRewriteIT`, `JdbcBatchIT`) --
but it is **not a measured macro win**, and this doc records that honestly rather than claiming one.

## Full sweep (native/pgjdbc, median ops/sec)

This run reads ~2-4 points lower across several native legs than run 010 (host variance -- no code
changed on the read/single-write paths since run 010, only the multi-values batch path), so treat the
small movements as noise. Everything remains at parity-or-ahead:

| workload | native | compat | pgjdbc | nat/jdbc (010) | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| select-1 | 70,338 | 68,717 | 68,359 | 103% (101%) | 101% |
| select-by-id | 60,911 | 59,604 | 59,245 | 103% (101%) | 101% |
| prepared | 68,743 | 67,949 | 68,008 | 101% (101%) | 100% |
| insert | 51,219 | 50,400 | 48,567 | 105% (104%) | 104% |
| update | 46,322 | 45,648 | 46,540 | 100% (101%) | 98% |
| returning | 48,122 | 47,445 | 46,311 | 104% (103%) | 102% |
| mixed | 53,875 | 53,777 | 55,271 | 97% (100%) | 97% |
| types | 801,135 | 741,414 | 809,473 | 99% (103%) | 92% (97%) |

`types` at 99% and `mixed` at 97% are within noise of the run-010 readings (103%/100%); nothing in
those decode paths changed since run 010. `types` native bytes/op is 1,409 (run 010: 1,353; pgjdbc
902) -- essentially flat, still ~1.5x, unchanged as expected.

## batch-insert variants (median ops/sec)

| variant | native | compat | pgjdbc | nat/jdbc (010) |
| --- | --: | --: | --: | --: |
| default | 392,189 | 393,437 | 361,779 | 108% (110%) |
| rewrite | 671,739 | 569,876 | 697,974 | 96% (95%) |
| rewrite+arr | -- | 657,059 | -- | 94%* (94%) |

- **default batch holds at 108%** -- the binary timestamp encode from run 010, unchanged.
- **rewrite stays ~96%**, the null result above. compat `rewrite+arr` holds at 94% of the pgjdbc
  rewrite leg.

## Pipeline legs -- unchanged

| leg (native) | anchor | run 010 | run 011 |
| --- | --- | --: | --: |
| pipeline-mixed | sequential mixed | 4.7x | 4.8x |
| pipeline-select | select-by-id | 6.4x | 6.2x |
| pipeline-insert | batch-insert (default) | 87% | 87% |

## Bottom line

The multi-values chunk-SQL caching is sound and stays in, but it produced **no measurable change in
the macro benchmark**: `batch-insert` rewrite is unchanged at ~96% of pgjdbc, because the eliminated
build+parse was not the dominant cost on that path and the saving is below the noise floor. The
remaining ~4-5% on the rewrite leg is elsewhere (parameter bind + server execution), and confirming
any client-side micro-optimization there now requires the **JMH harness (N5.1)** rather than the
macro bench. Every other native workload remains at parity-or-ahead; the small dips vs run 010 are
host-variance noise, not regressions.

## Reproducing

```bash
scripts/pg-docker.sh up
scripts/benchmark.sh
scripts/pg-docker.sh down
```

Raw CSVs: `results/benchmark/20260713-102303/` (symlinked as `results/benchmark/latest`).

## What is next

1. **Build the JMH micro-harness (N5.1).** It is now the blocker for measuring any further per-call
   client optimization (the rewrite bind path, the statement-scratch idea, decode micro-tweaks): the
   macro bench's 3-5% noise swamps them, as this run demonstrates.
2. **`types` bytes/op (1.5x pgjdbc)** -- binary array decode without per-element `Integer` boxing;
   a GC-pressure item, throughput is already at parity.
3. **Accept the rewrite leg at parity-minus-noise.** It is a near-tie (96%); absent a JMH-measured
   bind-path win, it is not worth further macro-driven churn.
