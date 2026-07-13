# Benchmark: pg-java vs pgjdbc (run 010) -- binary timestamptz + write-side allocation

The run that measures three decode/encode changes aimed at the remaining deficits from run 009:

1. **Binary `timestamptz` decode** (`e0543b6`, N5.5) -- `timestamptz` decoded via text (String +
   substring parse + `OffsetDateTime`), the costliest per-value cost in `types`. Now decodes the
   int8-microseconds binary form, rendered in the session zone so the returned offset still matches
   the text form (the binary form is offset-less UTC). `CodecContext` gained the session `ZoneId`.
2. **Reused `ByteSlice` on the `SimpleRow` decode path** (`2536ca6`, N5.7) -- `getObject`/`get`/
   `getBytes` allocated a fresh `ByteSlice` per non-scalar value; one instance is now re-aimed per
   column.
3. **Binary `timestamp`/`timestamptz` parameter encode** (`de17508`, N5.7) -- `setTimestamp` bound a
   `LocalDateTime` via `value.toString()` + charset bytes on every row; now writes 8 bytes straight
   to the wire buffer.

Date: 2026-07-13. Method: `scripts/benchmark.sh`, closed-loop, `--threads 4`, `--rows 50000`,
against PostgreSQL 16.6 (Debian, Docker), JVM 21.0.11. pgjdbc is **42.7.13**; pg-java native + compat
are the local build (`driver-version=0.1`). Reported number is the **median across repeats**. As
always, **absolute ops/sec are NOT comparable across runs** -- every claim is a within-run
native/pgjdbc (or compat/pgjdbc) ratio, and pgjdbc is the stable reference, so the cross-run ratio
comparisons below are legitimate.

## Headline: the two run-009 deficits crossed parity

| workload (native/pgjdbc) | run 009 | **run 010** |
| --- | --: | --: |
| **types** | 87% | **103%** |
| **batch-insert** (default) | 98% | **110%** |

- **`types` went from the worst deficit to ahead of pgjdbc.** Removing the timestamptz text-parse
  chain (fix 1) and the per-value `ByteSlice` (fix 2) is both a throughput and an allocation win.
- **`batch-insert` default reached 110%.** The binary timestamp encode (fix 3) replaced a per-row
  `String` with 8 bytes on the wire, and the saving compounds across the batch.

## Single-statement + write sweep (native/pgjdbc, median ops/sec)

| workload | native | compat | pgjdbc | nat/jdbc (009) | com/jdbc |
| --- | --: | --: | --: | --: | --: |
| select-1 | 69,887 | 69,325 | 68,902 | 101% (103%) | 101% |
| select-by-id | 60,655 | 59,416 | 60,105 | 101% (102%) | 99% |
| prepared | 69,963 | 68,689 | 69,136 | 101% (101%) | 99% |
| **insert** | 51,507 | 50,894 | 49,614 | **104%** (100%) | 103% |
| update | 46,933 | 46,176 | 46,554 | 101% (101%) | 99% |
| **returning** | 48,955 | 47,946 | 47,462 | **103%** (100%) | 101% |
| **mixed** | 54,473 | 53,707 | 54,616 | **100%** (98%) | 98% |
| **types** | 858,168 | 806,804 | 829,601 | **103%** (87%) | **97%** (78%) |

- The reads (`select-1`, `select-by-id`, `prepared`, `update`) are at parity, unchanged -- these
  paths were already there and none of the three fixes touch them.
- **`insert` (104%), `returning` (103%), `mixed` (100%)** all crossed parity from the binary
  timestamp encode (each binds a `Timestamp`); `mixed` also benefits from fix 2 on its
  `getBigDecimal`.
- **compat `types` tracked native: 78% -> 97%**, near parity (compat unwraps to the same core).

## Allocation -- `types` (native bytes/op, lower is better)

| run | native bytes/op | vs pgjdbc (902) |
| --- | --: | --: |
| run 009 | 2,765 | 3.1x |
| **run 010** | **1,353** | **1.5x** |

**`types` native allocation roughly halved.** Fix 1 removed the timestamptz `ByteSlice` + String +
substring + `OffsetDateTime` chain (now an int8 read); fix 2 removed the per-value `ByteSlice` on the
numeric/uuid/array/timestamptz columns. The remaining 1.5x over pgjdbc is the array codec boxing an
`Integer` per element and the json/uuid columns materializing Strings -- allocation, not
throughput-critical now that `types` is ahead.

## batch-insert variants (median ops/sec)

| variant | native | compat | pgjdbc | nat/jdbc |
| --- | --: | --: | --: | --: |
| default | 399,639 | 398,566 | 362,906 | **110%** |
| rewrite | 671,445 | 561,230 | 706,221 | 95% |
| rewrite+arr | -- | 666,830 | -- | 94%* |

- **default batch is now 110% of pgjdbc** (was 98% in run 009) -- the binary timestamp encode.
- **rewrite stays 95%** -- unchanged and **not addressed by this run**. The multi-VALUES rewrite
  collapses N rows into one statement; its remaining gap is the rewrite-template rebuild, a separate
  lever (N5.7 "cached rewrite templates"), not the per-row encode. compat `rewrite+arr` recovers to
  666,830 (*94% of the pgjdbc rewrite leg).

## Pipeline legs -- unchanged, no regression

The `pipeline-*` legs are native-only and untouched by these fixes; within-run ratios held:

| leg (native) | anchor | run 009 | run 010 |
| --- | --- | --: | --: |
| pipeline-mixed | sequential mixed | 4.8x | 4.7x |
| pipeline-select | select-by-id | 6.3x | 6.4x |
| pipeline-insert | batch-insert (default) | 87% | 87% |

## Bottom line

All three fixes did their job. **`types` went 87% -> 103%** (and its native allocation halved,
2,765 -> 1,353 bytes/op) from binary timestamptz decode + `ByteSlice` reuse; **the write paths
crossed parity** (`batch-insert` 98% -> 110%, `insert` 104%, `returning` 103%, `mixed` 100%) from
binary timestamp encode. Every measured **native** workload is now at parity-or-ahead of pgjdbc
**except `batch-insert` rewrite (95%)** -- the one lever this run did not touch. No regression on the
reads or the pipeline legs.

## Reproducing

```bash
scripts/pg-docker.sh up
scripts/benchmark.sh
scripts/pg-docker.sh down
```

Raw CSVs for this run: `results/benchmark/20260713-090624/` (symlinked as
`results/benchmark/latest`).

## What is next

1. **`batch-insert` rewrite (95%)** -- the only sub-parity native workload left. Cache the
   multi-VALUES rewrite template (N5.7 "cached rewrite templates") so the per-flush SQL rebuild goes
   away.
2. **`types` bytes/op (1.5x pgjdbc)** -- binary array decode without per-element `Integer` boxing,
   and cheaper uuid/json materialization; throughput is already ahead, so this is a GC-pressure item.
3. **Statement-held parameter arrays (N5.7)** -- deferred from this batch: the per-execute
   `typeOids`/`slots`/`codecs` arrays. The safe form is a statement-owned scratch on the
   single-execute path only (the batch/pipeline paths keep multiple `Deferred`s in flight, and
   `executeCached` lets the resolved `typeOids` escape into the statement cache key), so it is a
   correctness-sensitive refactor targeting paths already at parity -- low priority.
