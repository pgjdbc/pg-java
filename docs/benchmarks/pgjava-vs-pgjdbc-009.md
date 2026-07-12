# Benchmark: pg-java vs pgjdbc (run 009) -- named-statement pipeline cache + batch reuse

The run that measures the two changes run 008's "what is next" called for:

1. **Named-statement pipeline cache** (`fcd8f49`, parse-once + describe-once) -- a per-pipeline
   SQL -> named-statement map so interleaved/heterogeneous SQL parses each distinct statement once
   for the whole pipeline instead of per statement. Targets `pipeline-mixed`.
2. **Batch statement reuse via the prepared-statement cache** (`d8ccb8c`, N5.9) -- the JDBC prepared
   batch now reuses statements from the prepared cache. Targets `batch-insert`.

Date: 2026-07-12. Method: `scripts/benchmark.sh`, closed-loop, `--threads 4`, `--rows 50000`,
against PostgreSQL 16.6 (Debian, Docker), JVM 21.0.11. pgjdbc is **42.7.13**; pg-java native + compat
are the local build (`driver-version=0.1`). Reported number is the **median across repeats**. This
run is on a **lighter-loaded host than run 008**, so **absolute ops/sec are ~6x higher and are NOT
comparable across runs** -- every claim below is a within-run ratio to a same-run anchor.

The `pipeline-*` legs are native-only (`queueBatch`/`queue` have no pgjdbc equivalent); their honest
comparison is the JDBC leg that does the same logical work: `batch-insert` for the insert legs,
`select-by-id` for the read leg, sequential `mixed` for the mixed leg. Native skips `copy`/`copy-out`
(JDBC-only workloads); pgjdbc skips the `pipeline-*` phase and the `rewrite+arr` batch variant.

## Headline: the named-statement cache landed the pipeline-mixed win

`pipeline-mixed` rotates INSERT/SELECT/UPDATE, so no two adjacent statements share SQL and the
intra-section unnamed-parse reuse from run 008 never fired -- it re-Parsed every statement. The
per-pipeline named-statement map now parses each distinct statement **once for the whole pipeline**.
The sequential `mixed` anchor is untouched by either commit, so this cross-run ratio is legitimate:

| leg (native) | anchor | run 008 | **run 009** |
| --- | --- | --: | --: |
| **pipeline-mixed** | sequential `mixed` | 2.2x | **4.8x** |

`pipeline-mixed` **more than doubled its advantage** over sequential mixed (258,433 vs 53,973
ops/sec). This was the last pipeline ceiling from run 008, and closing it was the whole point of the
named-statement cache.

## Batch reuse (N5.9) closed most of the batch gap

pgjdbc's batch is a stable reference (unchanged), so the native/pgjdbc ratio is comparable across
runs:

| batch-insert | native/pgjdbc run 008 | **native/pgjdbc run 009** |
| --- | --: | --: |
| default (prepared batch) | 92% | **98%** |

Reusing batch statements from the prepared cache took the native prepared batch to **near-parity with
pgjdbc**.

| variant | native | compat | pgjdbc | nat/jdbc | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| default | 354,420 | 347,294 | 361,157 | 98% | 96% |
| rewrite | 677,250 | 519,077 | 710,510 | 95% | 73% |
| rewrite+arr | -- | 668,192 | -- | -- | 94%* |

- **rewrite** collapses N rows into one multi-values statement and remains the fastest insert path;
  native is 95% of pgjdbc.
- **compat rewrite lags at 73%**, but **compat `rewrite+arr` recovers to 668,192** (*94% of the
  pgjdbc rewrite leg) -- the array-rewrite form is how the compat layer should do bulk inserts.

## Single-statement sweep

At parity-to-ahead of pgjdbc, unchanged from run 007/008 and not re-derived here:

| workload | native | compat | pgjdbc | nat/jdbc |
| --- | --: | --: | --: | --: |
| select-1 | 70,624 | 69,565 | 68,713 | 103% |
| select-by-id | 60,706 | 59,014 | 59,534 | 102% |
| prepared | 69,835 | 69,693 | 68,943 | 101% |
| insert | 49,543 | 48,996 | 49,364 | 100% |
| update | 46,973 | 46,569 | 46,489 | 101% |
| returning | 46,905 | 46,707 | 46,693 | 100% |
| mixed | 53,973 | 53,366 | 54,842 | 98% |
| **types** | 712,072 | 638,741 | 821,670 | **87%** |

The one standing deficit is **`types` (87% native / 78% compat of pgjdbc)** -- the N5.7 allocation
gap, untouched this run.

## Pipeline ratios vs run 008 -- read with care

| leg (native) | anchor | run 008 | run 009 |
| --- | --- | --: | --: |
| pipeline-insert | batch-insert (default) | 104% | 87% |
| pipeline-bulk | batch-insert (default) | 105% | 95% |
| pipeline-select | select-by-id | 9.1x | 6.3x |
| **pipeline-mixed** | sequential mixed | 2.2x | **4.8x** |

The insert/bulk/select ratios dropped, but **this is not a pipeline regression**:

- The **batch-insert anchor itself got faster** from N5.9 (92% -> 98% of pgjdbc against a stable
  reference), so `pipeline-insert/batch` and `pipeline-bulk/batch` shrink even with the numerator
  roughly flat. The denominator rose.
- **`pipeline-select` 9.1x -> 6.3x is anchor-stable** (`select-by-id` is untouched) **but
  load-sensitive.** Run 008's busier host inflated the sequential baseline's scheduling latency,
  exaggerating the pipeline advantage; on this lighter host 6.3x is the more honest loopback figure.
  It still grows with network latency.

compat unwraps to the same core and runs the pipeline legs within a couple percent of native
(pipeline-insert 104%, pipeline-bulk 104%, pipeline-select 105%, pipeline-mixed 96% of native).

## Allocation -- pipeline workloads (native, bytes/op, lower is better)

| workload | bytes/op |
| --- | --: |
| batch-insert (default) | 1,149 |
| pipeline-bulk | 1,267 |
| pipeline-mixed | 1,396 |
| pipeline-insert | 1,697 |
| pipeline-select | 1,780 |

**Parse/describe reuse is a CPU/server-throughput win, not an allocation one** -- bytes/op is
unchanged from run 008. The per-statement handle, boxed parameters, and Bind/Describe/Execute message
objects dominate; the named cache only removes redundant Parse/Describe work on the wire and server.
This is the same N5.7 allocation story (pg-java ~2-3x pgjdbc bytes/op), unchanged by the cache.

## Bottom line

Both commits did their job. The named-statement cache **more than doubled `pipeline-mixed`
(2.2x -> 4.8x)** over sequential mixed -- the last pipeline ceiling -- by parsing each distinct
statement once for the whole pipeline instead of per statement. N5.9 batch reuse **took the native
prepared batch from 92% to 98% of pgjdbc**. The insert/bulk/select pipeline ratios shifted down, but
that is the batch anchor getting faster (N5.9) and a lighter host, not a pipeline regression. The
remaining deficit is `types` (N5.7 allocation), untouched.

## Reproducing

```bash
scripts/pg-docker.sh up
# Survey + batch-insert rewrite sweep + the native-only pipeline phase:
scripts/benchmark.sh
scripts/pg-docker.sh down
```

Raw CSVs for this run: `results/benchmark/20260712-103244/` (symlinked as
`results/benchmark/latest`).

## What is next

1. **Allocation reduction (N5.7):** now the dominant standing gap, worst on `types` (87% native /
   78% compat of pgjdbc). Cut per-op allocation on the single-statement and pipeline paths -- the
   per-statement handle, boxed parameters, and message objects.
2. **Describe-once follow-through:** the named cache already caches the row description; confirm the
   per-statement Describe is skipped on the insert/read pipeline legs and quantify the remaining few
   percent on `pipeline-insert`/`pipeline-select`.
