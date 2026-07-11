# Benchmark: pg-java vs pgjdbc (run 007) -- full workload sweep + batch rewrite

The first run to pair a **broad single-statement workload sweep** (11 workloads) with the
**batch-insert rewrite** comparison that runs 005/006 tracked. All three drivers on the same
server, same JVM.

Date: 2026-07-11. Method: `pg-java-bench`, closed-loop, `--threads 4`, against PostgreSQL 16.6
(`server=external`), JVM 21.0.11. pgjdbc is **42.7.13**; pg-java native + compat are the local
build (`driver-version=0.1`). Reported number is the **median across repeats** (bench
`TableReporter` convention); percentiles are taken from the median-throughput repeat, not averaged.

Two phases with slightly different harness settings:

- **Workload sweep** (`select-1`, `insert`, `types`, ... 11 workloads): `--duration 5s --warmup 2s`,
  **4 repeats** each.
- **Batch-insert** (`--batch-size 100`): `--duration 8s --warmup 3s`, **6 repeats**, three rewrite
  modes. Rewrite flags: native `rewriteBatchUsingArrays=on` (the `arrays` column); compat + pgjdbc
  `reWriteBatchedInserts=true` (the `on` column); compat also swept the array rewrite.

> The native driver's `copy` / `copy-out` legs were not captured in this run, so those two rows are
> compat + pgjdbc only.

## Batch-insert @ batch 100 (ops/sec, higher is better)

| driver | default (off) | pgjdbc-style rewrite (on) | array rewrite | best speedup |
| --- | --: | --: | --: | --: |
| pg-java-native | 321,917 | -- | **653,020** | 2.03x |
| pg-java-compat | 322,821 | 501,846 | **635,657** | 1.97x |
| pgjdbc-42.7.13 | 348,042 | **678,364** | -- | 1.95x |
| **native / pgjdbc** | **92%** | -- | **96%** (best/best) | -- |

- **At their defaults, pg-java trails pgjdbc slightly: native 322K vs pgjdbc 348K = 92%**; compat is
  level with native (323K).
- **At their best, native's array rewrite (653K) reaches 96% of pgjdbc's multi-values rewrite
  (678K)** -- a near-tie, with rewrite roughly doubling every driver (~2x).
- **The array rewrite is the faster rewrite for pg-java**: compat's array path (636K) beats its
  pgjdbc-style path (502K) by 27%. native only ran the array path.

### Batch-insert allocation & tail latency

| driver | mode | bytes/op | p99_us |
| --- | :-: | --: | --: |
| pg-java-native | off / arrays | 1,149 / 1,514 | 1,851 / 878 |
| pg-java-compat | off / on / arrays | 1,245 / 1,319 / 1,634 | 1,942 / 1,095 / 881 |
| pgjdbc-42.7.13 | off / on | 574 / 551 | 1,663 / 833 |

- **Allocation is still the one structural batch deficit (N5.7): ~2-3x more bytes/op than pgjdbc**,
  and the array rewrite makes it slightly worse (native 1,514 vs pgjdbc 551, ~2.7x). Throughput and
  p99 are otherwise at parity at best.

## Workload sweep (ops/sec median, higher is better)

| workload | native | compat | pgjdbc | native/pgjdbc |
| --- | --: | --: | --: | --: |
| select-rows | 8,227,940 | 7,101,016 | 7,635,487 | 108% |
| update | 46,851 | 45,556 | 44,327 | 106% |
| select-1 | 70,257 | 68,811 | 66,940 | 105% |
| select-by-id | 61,162 | 58,000 | 58,304 | 105% |
| prepared | 69,430 | 68,485 | 66,629 | 104% |
| returning | 46,787 | 44,939 | 44,894 | 104% |
| insert | 49,503 | 47,556 | 48,187 | 103% |
| mixed | 53,521 | 52,929 | 53,697 | 100% |
| **types** | **632,307** | 607,360 | **749,608** | **84%** |
| copy | -- | 804,085 | 785,716 | (compat 102%) |
| copy-out | -- | 3,084,188 | 3,022,878 | (compat 102%) |

- **pg-java-native is at parity-to-ahead on 8 of 9 single-row workloads (100-108%)** -- it edges
  pgjdbc on the pure protocol paths (`select-1` 105%, `select-rows` 108%, `update` 106%).
- **The one clear throughput deficit is `types` at 84%** (native 632K vs pgjdbc 750K). This is the
  workload that binds/decodes the widest set of column types, and it lines up with the allocation
  gap below -- a good candidate to profile next.
- **compat's COPY paths match pgjdbc** (102% on both `copy` and `copy-out`).

### Workload-sweep allocation -- bytes/op (lower is better)

| workload | native | compat | pgjdbc |
| --- | --: | --: | --: |
| types | 2,835 | 2,807 | 904 |
| returning | 1,712 | 1,808 | 888 |
| insert | 1,384 | 1,504 | 544 |
| mixed | 1,288 | 1,339 | 755 |
| select-by-id | 1,160 | 1,200 | 807 |
| prepared | 824 | 872 | 536 |
| select-1 | 592 | 592 | 512 |
| update | 536 | 624 | 216 |
| select-rows | 401 | 401 | 359 |

- **The allocation gap is systemic, not batch-specific:** pg-java allocates ~1.5-3x more bytes/op
  than pgjdbc across nearly every workload, worst on `types` (2,835 vs 904, ~3.1x) and `returning`
  (1,712 vs 888, ~1.9x). Read-only paths are closest (`select-1` 592 vs 512, `select-rows` 401 vs
  359). This is the same N5.7 story the batch numbers show, now confirmed across the board.

## Bottom line

On single-statement workloads **pg-java-native matches or slightly beats pgjdbc on throughput
everywhere except `types` (84%)**, and on batch-insert it reaches **96% of pgjdbc at best** via the
array rewrite (which is pg-java's faster rewrite path, +27% over pgjdbc-style). The consistent
weakness is **allocation (N5.7): ~1.5-3x more bytes/op than pgjdbc on almost every workload**,
peaking on the type-heavy `types` path -- which is also the only place throughput slips. Allocation,
not speed, remains the gap to close.

## Reproducing

```bash
./scripts/pg-docker.sh up
# Broad workload sweep (5s/2s, 4 repeats) + batch-insert (8s/3s, 6 repeats, 3 rewrite modes)
scripts/run-pgjava-vs-pgjdbc.sh          # sweep, default settings
for mode in off on rwarr; do
  REWRITE=$mode BATCH_SIZE=100 REPEAT=6 DURATION=8s WARMUP=3s THREADS=4 \
    WORKLOAD=batch-insert RESULTS_DIR=results/best-007 scripts/run-pgjava-vs-pgjdbc.sh
done
python3 scripts/aggregate-sweep.py results/best-007
./scripts/pg-docker.sh down
```

Raw CSVs for this run: `results/benchmark/20260711-142447/` (symlinked as `results/benchmark/latest`).

## What is next

1. **Allocation reduction (N5.7):** still the dominant gap, now shown to be workload-wide, not just
   batch. Prioritize the `types` decode/bind path (worst bytes/op *and* the only throughput miss).
2. **`types` throughput (84%):** profile the wide-column bind/decode path; likely the same root
   cause as its allocation.
3. **Native COPY coverage:** wire the native driver into the `copy` / `copy-out` bench legs so all
   three drivers are comparable there.
