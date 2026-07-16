# Benchmark: pg-java vs pgjdbc (run 012) -- single-Sync multi-values batch execution

The run that measures **ADR-0021** (`bf2b574`): the multi-row `VALUES` batch rewrite
(`reWriteBatchedInserts` / `rewriteBatchUsingMultipleValues`) used to run each power-of-two chunk of a
batch through a separate blocking `core.execute` + drain-to-ReadyForQuery, so a 100-row batch cost
**three serial network round trips** (chunks 64+32+4) versus the array rewrite's one. It now runs all
chunks over a single pipelined `Sync` section via the new `CoreConnection.executeMultiStatementBatch`,
reusing the persistent prepared-statement cache so each distinct chunk SQL is Parsed once and reused
across batches.

Date: 2026-07-15. Method: `scripts/benchmark.sh`, closed-loop, `--threads 4`, `--rows 50000`, batch
100, against PostgreSQL 16.6 (Debian, Docker, `server=external`), JVM 21.0.11. pgjdbc is **42.7.13**;
pg-java native + compat are the local build. Median across repeats; within-run ratios are the primary
signal (absolute ops/sec are not comparable across runs). Raw CSVs:
`results/benchmark/20260715-190537/`.

## Headline: the rewrite leg reaches pgjdbc parity on throughput and latency -- at an allocation cost

The target cell is compat **`batch-insert` rewrite** (the multi-values path). It was 81% of pgjdbc on
the serial path, regressed to 61% when routed through `PgPipeline` (run not published; see below), and
now sits at **parity**:

| compat batch-insert rewrite | serial (`20260714-173142`) | **one-Sync (this run)** |
| --- | --: | --: |
| ops/sec (median) | 555,056 | **675,796** |
| vs pgjdbc (same run) | 81% | **100%** |
| p50 latency | 744 us | **622 us** |
| p99 latency | 969 us | **828 us** |
| bytes/op | 709 | **1,354** |
| bytes/op vs pgjdbc | 129% | **246%** |

Within this run, pgjdbc's own rewrite leg is 679,015 ops/s at p50 616 us / p99 823 us and 551 bytes/op,
so pg-java compat is now **at throughput and latency parity** (both within 1%) and **2.46x its
allocation**.

**Throughput and latency: goal achieved.** Collapsing the three serial `Sync` round trips into one
lifted throughput +22% (555k -> 676k) to a dead heat with pgjdbc, and cut per-batch p50 latency 16%
(744 -> 622 us) -- exactly the round-trip win the change set out to get, and the same shape as the array
rewrite (a single statement, single round trip).

**Allocation: a regression.** Bytes/op nearly doubled (709 -> 1,354), from 129% of pgjdbc to 246%. The
cause is the new primitive's encoding strategy: it **materializes every chunk's parameters up front**
(`encodeMaterialized` -> `byte[][]`) so the whole batch is encoded while the connection is idle (which
lets a bad parameter fail before any byte is sent, and gives the declared type OIDs for the statement-
cache lookup). The serial path instead used **write-through** encoding (`encodeDeferred`): each value
was written straight into the outbound buffer as its `Bind` was appended, with no intermediate
`byte[][]`. For a 100-row / 2-column batch that is ~200 materialized value arrays plus the per-chunk
`Encoded` holders now allocated per batch. This is a throughput/latency win bought with GC pressure, not
a free win, and this doc records that honestly.

The regressed `PgPipeline` attempt is worth remembering: it *lowered* both axes (427k ops/s, p50 998 us)
because a pipeline scopes its named statements to one `executeBatch` and Closes them at the end, so every
batch re-Parsed the chunk statements. ADR-0021's primitive avoids that by reusing the connection's
persistent statement cache -- validated here by `BatchMultiValuesRewriteIT`'s reuse regression test
(`pg_prepared_statements` stays bounded across batches) and, at the wire level, by
`CoreConnectionMultiStatementBatchTest` (one `Sync` for all chunks).

## batch-insert variants (median ops/sec; bytes/op in the second block)

| variant | native | compat | pgjdbc | nat/jdbc | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| default | 374,292 | 375,068 | 343,576 | 109% | 109% |
| rewrite | 753,719 | 675,580 | 677,014 | 111% | **100%** |
| rewrite+arr | -- | 752,317 | -- | -- | -- |

| variant (bytes/op) | native | compat | pgjdbc | com/jdbc |
| --- | --: | --: | --: | --: |
| default | 677 | 773 | 574 | 135% |
| rewrite | 597 | **1,354** | 551 | **246%** |
| rewrite+arr | -- | 693 | -- | -- |

- **`rewrite` (multi-values) reaches 100% of pgjdbc** on throughput, up from 81% -- the headline. The
  bytes/op is the regression above.
- **native `rewrite` (the array rewrite) is unchanged** at 111% / 597 bytes/op: ADR-0021 touches only
  the multi-values path, not the array path. compat `rewrite+arr` (compat forced onto the array rewrite)
  is likewise unchanged at 752k / 693 bytes/op. Both confirm the change is isolated to the multi-values
  execution.
- **default batch holds at 109%**, unchanged.

## Full sweep (median ops/sec; parity-or-ahead everywhere)

| workload | native | compat | pgjdbc | nat/jdbc | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| select-1 | 71,617 | 69,467 | 67,172 | 107% | 103% |
| select-by-id | 61,788 | 60,363 | 58,715 | 105% | 103% |
| select-rows | 8,021,646 | 7,227,398 | 7,431,627 | 108% | 97% |
| prepared | 70,653 | 69,038 | 67,979 | 104% | 102% |
| insert | 52,104 | 49,854 | 48,620 | 107% | 103% |
| update | 47,735 | 45,929 | 45,685 | 104% | 101% |
| returning | 49,307 | 47,743 | 45,502 | 108% | 105% |
| types | 792,709 | 744,368 | 785,184 | 101% | 95% |
| copy | -- | 804,739 | 779,480 | -- | 103% |
| copy-out | -- | 3,205,536 | 3,128,572 | -- | 102% |
| mixed | 55,193 | 54,479 | 53,079 | 104% | 103% |

Every non-batch workload is at parity-or-ahead and consistent with prior runs; nothing outside the
multi-values batch path changed, and nothing else moved. The allocation profile on the non-batch legs is
unchanged from run 011 (native ~1.3-2.5x pgjdbc on the write/decode paths; compat COPY-in a standout at
32% of pgjdbc).

## Pipeline legs (native-only, unchanged)

| leg | native ops/sec | compat ops/sec |
| --- | --: | --: |
| pipeline-insert | 329,253 | 337,825 |
| pipeline-bulk | 365,234 | 383,561 |
| pipeline-select | 368,884 | 384,258 |
| pipeline-mixed | 255,442 | 242,467 |

Unaffected by this change; listed for continuity.

## Bottom line

ADR-0021 did what it set out to do on the axis it targeted: the multi-values rewrite went from 81% to
**100% of pgjdbc throughput** and from a 744 us to a **622 us p50** by collapsing three serial round
trips into one, while keeping the persistent statement caching that the earlier `PgPipeline` attempt
lost (which is why that attempt regressed to 61%). The cost is an **allocation regression** -- 709 ->
1,354 bytes/op, now 2.46x pgjdbc -- introduced by materializing every chunk's parameters up front
instead of streaming them write-through. The throughput/latency win is real and validated; the
allocation regression is real and has a clear, contained fix (below). Net, the leg is a throughput tie
with pgjdbc that currently trades GC for that tie.

## What is next

1. **Recover the allocation with write-through encoding.** Switch `executeMultiStatementBatch` from the
   materialized `encodeMaterialized` (`byte[][]`) to the write-through `encodeDeferred` path
   `executeBatch` already uses, so chunk values encode straight into the outbound buffer with no
   intermediate `byte[][]`. The one wrinkle is that a codec that throws only at *encode* time then
   surfaces mid-stream (after some `Bind`s are buffered) rather than up front; `executeBatch` already
   has the pattern for this (`batchResolutionFailure` + drain to ReadyForQuery), and with a single Sync
   nothing has committed, so the batch still fails all-or-nothing cleanly. Expected to bring bytes/op
   back toward the serial ~709 (or below) while keeping the round-trip win -- turning the tie into a
   throughput tie without the GC cost. This is the recommended immediate follow-up.
2. **Re-benchmark after (1)** to confirm bytes/op drops back to ~parity-plus with throughput held at
   ~100%.
3. **JMH micro-harness (N5.1, still unbuilt).** As run 011 noted, sub-5% client-side movements on the
   bind path are below the macro bench's noise floor; the remaining fine-grained allocation/CPU work on
   the rewrite bind path needs the micro-harness to measure.

## Reproducing

```bash
scripts/benchmark.sh
```

Raw CSVs: `results/benchmark/20260715-190537/`. Compared against the last serial run
`results/benchmark/20260714-173142/` (same method and host) for the before/after.
