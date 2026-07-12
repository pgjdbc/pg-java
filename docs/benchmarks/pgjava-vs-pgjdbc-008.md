# Benchmark: pg-java vs pgjdbc (run 008) -- pipeline workloads + parse reuse

The first run to exercise the **general pipelining API** (ADR-0019) as benchmark workloads, and to
measure the effect of the **unnamed-statement parse reuse** landed in this branch. Four new
native-only pipeline legs: `pipeline-insert`, `pipeline-bulk`, `pipeline-select`, `pipeline-mixed`.

Date: 2026-07-12. Method: `scripts/benchmark.sh`, closed-loop, `--threads 4`, `--rows 50000`,
against PostgreSQL 16.11 (Docker), JVM 21.0.7. pgjdbc is **42.7.13**; pg-java native + compat are the
local build (`driver-version=0.1`). Reported number is the **median across repeats**. This was a
longer-duration run on a busier host than run 007, so the **absolute ops/sec are ~6x lower and are
NOT comparable across runs** -- every claim below is a within-run ratio to a same-run anchor, and
those ratios reproduced across two independent runs.

The pipeline workloads are native-only (`queueBatch`/`queue` have no pgjdbc equivalent), so the
runner skips them on pgjdbc; their honest comparison is the JDBC leg that does the same logical work:
`batch-insert` for the insert legs, `select-by-id` for the read leg, sequential `mixed` for the
mixed leg. `pipeline-*` sizing matches `batch-insert` (same `--batch-size 100`, same
`--batch-execute-every 100` commit cadence, one round trip per chunk).

## Pipeline workloads (native, ops/sec median, higher is better)

| workload | ops/sec | same-run anchor | ratio |
| --- | --: | --- | --: |
| batch-insert (default) | 60,440 | -- | -- |
| **pipeline-insert** | 62,916 | batch-insert (default) | **104%** |
| **pipeline-bulk** | 63,451 | batch-insert (default) | **105%** |
| batch-insert (rewrite) | 137,520 | batch-insert (default) | 228% |
| **pipeline-select** | 79,877 | select-by-id (8,740) | **9.1x** |
| **pipeline-mixed** | 16,908 | sequential mixed (7,720) | **2.2x** |

- **`pipeline-insert` and `pipeline-bulk` match the prepared JDBC batch (104-105%).** Per-row
  pipelining (`queue` per row) and the bulk-bind form (`queueBatch` over all sets) both reach the
  same throughput as `PreparedStatement.executeBatch`, because all three now pay one Parse per
  100-row section. None beats the multi-values/array rewrite (228%), which collapses N rows into one
  statement -- a different class of win.
- **`pipeline-select` does 9.1x the lookups/sec of sequential `select-by-id`** -- the read-pipelining
  win, collapsing one round trip per lookup to one per 100-lookup chunk. On loopback this is
  understated (round-trip latency is small); it grows with network latency.
- **`pipeline-mixed` reaches 2.2x sequential `mixed`** -- real, but the smallest multiple, because it
  is the one workload that re-Parses every statement (see below).
- compat (pg-java's pgjdbc-compat layer) unwraps to the same core and runs the pipeline legs too,
  landing within a couple percent of native on all four.

## The effect of unnamed-statement parse reuse

The general pipeline's `queue()` used to send a Parse for every statement, re-planning identical SQL
per row. It now reuses the unnamed statement's parse for consecutive same-SQL statements within a
section (reset at each Sync; see `PgPipeline`). Comparing the pipeline legs to their same-run anchors
before and after the change (both within-run ratios, so comparable across the two runs despite the
absolute-speed difference):

| leg | anchor | before reuse | after reuse |
| --- | --- | --: | --: |
| pipeline-insert | batch-insert (default) | 38% | **104%** |
| pipeline-select | select-by-id | 2.6x | **9.1x** |
| pipeline-bulk | batch-insert (default) | 103% | 105% |

- **`pipeline-insert` went from 38% to 104% of the prepared batch.** Re-planning the SQL on every
  row was the entire gap; eliminating the redundant Parse closed it.
- **`pipeline-select` went from 2.6x to 9.1x** over sequential point lookups -- with the per-lookup
  Parse gone, the round-trip savings dominate.
- **`pipeline-bulk` was unaffected** (103% -> 105%): the bulk-bind form already parsed once per run,
  so it had no redundant Parse to remove.

## Allocation -- pipeline workloads (native, bytes/op, lower is better)

| workload | bytes/op | note |
| --- | --: | --- |
| batch-insert (default) | 1,159 | JDBC prepared batch |
| pipeline-bulk | 1,298 | one `queueBatch` over all sets |
| pipeline-mixed | 1,384 | heterogeneous section |
| pipeline-insert | 1,667 | `queue` per row |
| pipeline-select | 1,743 | streams + decodes every row |

- **Parse reuse is a CPU/server-throughput win, not an allocation one** -- `pipeline-insert` bytes/op
  is unchanged (~1,667). The per-statement handle, boxed parameters, and Bind/Describe/Execute
  message objects dominate, and reuse only removes a small Parse object.
- **`pipeline-bulk` (1,298) sits just above `batch-insert` (1,159)** despite streaming with no
  per-set Bind object: the `queueBatch(List<Object[]>)` signature forces a per-set `Object[]` plus
  boxing at the API boundary, which the streaming `setLong/setString` batch avoids. The "zero per-set
  allocation" property is real on the wire path but is undercut by the input shape.
- This is the same N5.7 allocation story runs 006/007 tracked (pg-java ~2-3x pgjdbc bytes/op),
  unchanged by pipelining.

## Single-statement sweep and batch-insert

Consistent with run 007 and not re-derived here: on the single-row sweep native is at parity-to-ahead
of pgjdbc (this run: `select-1` 122%, `select-by-id` 113%, `insert` 109%, `update` 107%, `mixed`
101%), with the one deficit again on `types` (83%). `batch-insert` default is 92% of pgjdbc; the
rewrite is the faster path. Allocation is ~2-3x pgjdbc across the board, the standing N5.7 gap.

## Bottom line

The general pipelining API is now **at parity with the prepared JDBC batch for inserts
(104-105%)**, **9x faster than sequential point reads**, and **2.2x on heterogeneous sections**. The
unnamed-statement parse reuse was the decisive change for the per-statement paths, taking
`pipeline-insert` from 38% to 104% of the prepared batch and `pipeline-select` from 2.6x to 9.1x.
The remaining ceiling is `pipeline-mixed`: its INSERT/SELECT/UPDATE rotation means no two adjacent
statements share SQL, so intra-section unnamed reuse never triggers and it re-Parses every statement.
That is the workload a cross-statement named-statement cache would help (see below). Allocation
(N5.7) is unchanged and remains the standing gap, not pipelining-specific.

## Reproducing

```bash
scripts/pg-docker.sh up
# Survey + batch-insert rewrite sweep + the native-only pipeline phase (added this run):
DURATION=20s WARMUP=5s scripts/benchmark.sh
scripts/pg-docker.sh down
```

The pipeline legs run in `scripts/benchmark.sh`'s pipeline phase (`PIPELINE_WORKLOAD`), once at the
batch-phase sizing so `pipeline-insert` lines up with `batch-insert`.

Raw CSVs for this run: `results/benchmark/20260712-075550/` (symlinked as `results/benchmark/latest`).

## What is next

1. **Named-statement pipeline cache (targets `pipeline-mixed`):** a per-pipeline SQL -> named
   statement map so interleaved/heterogeneous SQL parses each distinct statement once for the whole
   pipeline instead of per statement. Gated to the named-capable query modes (not `UNNAMED_ONLY`),
   with `0A000`/`26000` invalidation and Close-at-end. This also enables skipping the per-statement
   Describe (cache the statement's row description), closing the last few percent on the insert/read
   legs. See the design note accompanying this run.
2. **Allocation reduction (N5.7):** unchanged from runs 006/007 -- the dominant gap, worst on
   `types`.
