# Benchmark: pg-java vs pgjdbc (run 013) -- write-through encoding recovers the multi-values allocation

The follow-up to run 012 (`0547cd5`): `CoreConnection.executeMultiStatementBatch` no longer materializes
each multi-values chunk's parameters up front (`encodeMaterialized` -> `byte[][]`). It resolves each chunk
up front while idle (codec + declared type OIDs, so a resolution error and the statement-cache lookup still
happen before any send) but encodes the value bytes **write-through** -- straight into the outbound buffer as
each `Bind` is appended, the path `executeBatch` already uses -- with no intermediate `byte[][]`. The whole
row-free batch is buffered and flushed once at the single `Sync` (as pgjdbc sends a rewritten INSERT batch),
so the batch stays strictly all-or-nothing.

Run 012 hit pgjdbc throughput parity on the multi-values rewrite but at 2.46x its allocation (1,354 bytes/op)
from that materialization. This run measures whether write-through recovers the allocation without giving
back the throughput/latency win. **It does.**

Date: 2026-07-16. Method: `scripts/benchmark.sh`, closed-loop, `--threads 4`, `--rows 50000`, batch 100,
against PostgreSQL 16.6 (Debian, Docker, `server=external`), JVM 21.0.11. pgjdbc is **42.7.13**; pg-java
native + compat are the local build. Median across repeats; within-run ratios are the primary signal. Raw
CSVs: `results/benchmark/20260716-090853/`.

## Headline: the multi-values rewrite is now at parity-or-ahead on all three axes

The whole arc of the compat `batch-insert` rewrite (the multi-values path), across the four runs that
changed its execution:

| compat batch-insert rewrite | throughput | vs pgjdbc | p50 | p99 | bytes/op |
| --- | --: | --: | --: | --: | --: |
| serial (per-chunk `core.execute`) | 555,056 | 81% | 744 us | 969 us | 709 |
| via `PgPipeline` (regressed) | 427,165 | 61% | 998 us | 1,264 us | 645 |
| one-Sync, materialized (run 012) | 675,796 | 100% | 622 us | 828 us | 1,354 |
| **one-Sync, write-through (this run)** | **708,737** | **102%** | **587 us** | **850 us** | **703** |

Within this run pgjdbc's own rewrite leg is 697,904 ops/s at p50 597 us / p99 843 us and 551 bytes/op, so
compat is now **slightly ahead on throughput (102%) and p50 latency (587 vs 597 us), at parity on p99, and at
1.28x its allocation** -- down from 2.46x.

- **Allocation recovered.** 1,354 -> 703 bytes/op, back to the serial baseline (709) and essentially flat vs
  pgjdbc's ratio there (128% now vs 129% on the serial path). The per-value `byte[]` churn the materialized
  path added is gone; values encode directly into the reused outbound buffer.
- **Throughput and latency held -- in fact improved.** 708k ops/s is the best of the four runs (+22% over
  serial), and p50 587 us is the lowest (-21% over serial). Removing the materialization and the
  intermediate flush shortened the per-batch path further rather than costing anything.

The net across the whole effort: the multi-values rewrite went from **81% of pgjdbc at 129% allocation** to
**102% at 128% allocation** -- a throughput and latency win with allocation held at baseline. The
one-round-trip execution (ADR-0021) supplies the throughput/latency; write-through keeps the allocation flat.

## batch-insert variants

Throughput (median ops/sec):

| variant | native | compat | pgjdbc | nat/jdbc | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| default | 388,790 | 387,783 | 352,836 | 110% | 110% |
| rewrite | 781,754 | 708,538 | 697,058 | 112% | **102%** |
| rewrite+arr | -- | 767,681 | -- | -- | -- |

Allocation (bytes/op):

| variant | native | compat | pgjdbc | com/jdbc |
| --- | --: | --: | --: | --: |
| default | 678 | 774 | 574 | 135% |
| rewrite | 597 | **703** | 551 | **128%** |
| rewrite+arr | -- | 693 | -- | -- |

- **`rewrite` (multi-values): 102% throughput, 703 bytes/op** -- the headline. Both axes at parity-or-ahead.
- native `rewrite` (the array rewrite) is unchanged at 112% / 597 bytes/op, and compat `rewrite+arr` at
  767k / 693 bytes/op -- the write-through change is isolated to the multi-values path, as expected.
- default batch holds at 110%.

## Full sweep (median ops/sec; parity-or-ahead everywhere)

| workload | native | compat | pgjdbc | nat/jdbc | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| select-1 | 70,522 | 69,713 | 67,375 | 105% | 103% |
| select-by-id | 60,764 | 59,786 | 59,486 | 102% | 101% |
| select-rows | 8,170,126 | 7,770,148 | 8,047,723 | 102% | 97% |
| prepared | 69,665 | 69,517 | 68,771 | 101% | 101% |
| insert | 51,829 | 51,110 | 49,069 | 106% | 104% |
| update | 46,985 | 46,792 | 45,767 | 103% | 102% |
| returning | 49,018 | 48,069 | 47,188 | 104% | 102% |
| types | 867,520 | 787,538 | 809,732 | 107% | 97% |
| copy | -- | 807,563 | 792,907 | -- | 102% |
| mixed | 54,126 | 53,490 | 54,006 | 100% | 99% |

Consistent with prior runs; nothing outside the multi-values batch path changed, and nothing moved beyond
run-to-run noise.

## Bottom line

Write-through encoding closed out the multi-values rewrite work: the allocation regression run 012 flagged
(2.46x pgjdbc) is gone (back to 1.28x, the serial baseline), and the throughput/latency parity from ADR-0021
is not only kept but slightly improved (102% throughput, 587 us p50, both marginally ahead of pgjdbc). The
compat `reWriteBatchedInserts` leg is now a faithful, at-or-ahead match for pgjdbc's rewritten INSERT batch on
throughput, latency, and -- within the driver's usual ~1.3x write-path overhead -- allocation.

## What is next

1. **Nothing further on the multi-values rewrite leg.** It is at parity-or-ahead on all three axes; there is
   no macro-visible headroom left, and any finer client-side tuning is below the bench's noise floor.
2. **Write-path allocation, broadly (native ~1.3-2.5x pgjdbc on insert/update/returning/types).** The batch
   legs now sit at the low end of that band (128-135%); the single-row write and decode paths remain the
   standing GC-pressure item, throughput already at parity. Confirming any per-call win there needs the JMH
   micro-harness (N5.1, still unbuilt), as run 011 noted.

## Reproducing

```bash
scripts/benchmark.sh
```

Raw CSVs: `results/benchmark/20260716-090853/`. The four-run arc above is
`20260714-173142` (serial), `20260715-135041` (PgPipeline), `20260715-190537` (materialized), and this run
(write-through) -- same method and host throughout.
