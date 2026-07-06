# Benchmark: pg-java vs pgjdbc (run 006) -- default vs best, fixed harness

Each driver at its **default** (no batch rewrite) and its **best** (batch rewrite on), on the
**fixed** harness (write table now truncated before every measured phase, commit f4ad3ce). This is
the first batch comparison with trustworthy variance -- run 005's rankings were distorted by write
table bloat; those are superseded here.

Date: 2026-07-06. Method: `pg-java-bench`, one shared benchmark-tuned `postgres:16` in Docker
(`fsync=off synchronous_commit=off full_page_writes=off shared_buffers=512MB`), workload
`batch-insert`, `--threads 4 --duration 8s --warmup 3s --rows 50000 --batch-size 100 --repeat 6`,
closed-loop. Reported number is the **median ops/sec (rows/sec) across 6 repeats**. Rewrite flags:
native `rewriteBatchUsingArrays=on`; compat + pgjdbc `reWriteBatchedInserts=true`.
pgjdbc is 42.7.4; native + compat are the local build.

**Variance is now tight** -- per-cell min/max spread across the 6 repeats: 1.02-1.08x for five of
the six cells (native default was the one exception at 1.55x). Contrast run 005's 5.8x. The
write-table-reset fix did its job, so these medians can be compared directly.

## batch-insert @ batch 100 (ops/sec, higher is better)

| driver | default (no rewrite) | best (rewrite on) | rewrite speedup |
| --- | --: | --: | --: |
| pg-java-native | 131,887 | 261,535 | 1.98x |
| pg-java-compat | 116,244 | 254,839 | 2.19x |
| pgjdbc-42.7.4  | 122,986 | 262,393 | 2.13x |
| **native / pgjdbc** | **107%** | **100%** | -- |

- **At their defaults, pg-java-native (132K) is on par with pgjdbc (123K)** -- 107%, i.e. a hair
  ahead but within a few percent. compat trails slightly at 116K (95% of pgjdbc).
- **At their best, all three converge: native 262K, compat 255K, pgjdbc 262K -- effectively a
  three-way tie** (native/pgjdbc = 100%). Batch rewrite roughly doubles every driver (~2x).
- This **corrects run 005's finding** that "pgjdbc's rewrite scales better" (it had native at
  66-68% of pgjdbc). That gap was write-table bloat, not the driver: on the fixed harness the
  rewrite paths are dead even.

## Allocation -- bytes/op (median across repeats, lower is better)

| driver | default | best (rewrite) |
| --- | --: | --: |
| pg-java-native | 2,138 | 1,634 |
| pg-java-compat | 2,114 | 1,610 |
| pgjdbc-42.7.4  | 574   | 551   |

- **The allocation gap is the one place pg-java is clearly behind and it is unchanged: ~3.7x
  (default) / ~3.0x (best) more bytes/op than pgjdbc**, regardless of rewrite. This is N5.7 and is
  now the *only* structural batch-insert deficit -- throughput is at parity.

## Tail latency -- p99 (microseconds, median-throughput repeat)

| driver | default | best (rewrite) |
| --- | --: | --: |
| pg-java-native | 4,211 | 2,568 |
| pg-java-compat | 5,677 | 2,460 |
| pgjdbc-42.7.4  | 5,218 | 2,265 |

Comparable across all three; rewrite roughly halves p99 for everyone (fewer round-trips per
`executeBatch`).

## Bottom line

On the fixed harness, at batch 100, **pg-java (native) matches pgjdbc on batch-insert throughput
both at default and at best** (107% / 100%), and the ~2x rewrite win is the same for all three
drivers. pg-java's remaining batch deficit is purely **allocation** (~3-4x bytes/op, N5.7), not
speed or round-trips.

## Reproducing

```bash
./scripts/pg-docker.sh up
for mode in off on; do
  REWRITE=$mode URL='jdbc:postgresql://localhost:5432/bench' DB_USER=bench DB_PASSWORD=bench \
    BATCH_SIZE=100 REPEAT=6 DURATION=8s WARMUP=3s THREADS=4 ROWS=50000 \
    WORKLOAD=batch-insert RESULTS_DIR=results/best-006 BUILD=$([ $mode = off ] && echo 1 || echo 0) \
    scripts/run-pgjava-vs-pgjdbc.sh
done
python3 scripts/aggregate-sweep.py results/best-006
./scripts/pg-docker.sh down
```

## What is next

1. **Allocation reduction (N5.7):** the sole remaining batch-insert gap (~3-4x bytes/op).
2. **Mixed-parameter batches:** batches mixing parameter types/values to stress bind/encode paths
   the uniform single-column insert does not.
