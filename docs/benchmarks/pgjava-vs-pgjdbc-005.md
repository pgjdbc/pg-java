# Benchmark: pg-java vs pgjdbc (run 005) -- batch-size sweep, repeated

**Rankings superseded by [run 006](pgjava-vs-pgjdbc-006.md)**, which re-ran them on a fixed
harness. The sweep's shape and method below still stand.

A longer, repeated **batch-size sweep** to firm up run 004's single-shot numbers.
`batch-insert` across batch sizes **1, 10, 100, 500, 1000**, with batch-rewrite both **off**
and **on**, for all three driver surfaces, **`--repeat 3`** per cell. Run from the new sweep
harness (`scripts/run-batch-sweep.sh`, one reactor build for the whole sweep) and aggregated by
`scripts/aggregate-sweep.py`.

Date: 2026-07-06. Method: `pg-java-bench`, one shared benchmark-tuned `postgres:16` in Docker
(`fsync=off synchronous_commit=off full_page_writes=off shared_buffers=512MB`),
`--threads 4 --duration 10s --warmup 3s --rows 50000 --repeat 3`, closed-loop. Reported number
is the **median ops/sec across the 3 repeats** (ops = rows inserted/sec), matching the bench's
own table-reporter summary. pgjdbc is 42.7.4; native + compat are the local build.

**Variance warning:** even with 3 repeats the spread is large (e.g. native batch-1000 rewrite-on
measured 267K / 176K / 189K across repeats -- a 1.5x range). Treat throughput ratios within
~20-30% as noise; only the large, consistent effects below are trustworthy. Longer runs / more
repeats are needed to settle fine rankings.

## Throughput vs batch size -- rewrite OFF (default pipelined path)

| batch | pg-java-native | pg-java-compat | pgjdbc-42.7.4 | native/pgjdbc |
| --: | --: | --: | --: | --: |
| 1 | 17,047 | 12,890 | 15,741 | 108% |
| 10 | 52,036 | 48,715 | 74,078 | 70% |
| 100 | 98,833 | 104,858 | 107,836 | 92% |
| 500 | 91,609 | 98,381 | 101,292 | 90% |
| 1000 | 126,718 | 92,281 | 96,826 | 131% |

## Throughput vs batch size -- rewrite ON

| batch | pg-java-native | pg-java-compat | pgjdbc-42.7.4 | native/pgjdbc |
| --: | --: | --: | --: | --: |
| 1 | 14,083 | 14,464 | 16,787 | 84% |
| 10 | 89,725 | 87,493 | 99,269 | 90% |
| 100 | 207,375 | 281,000 | 304,425 | 68% |
| 500 | 208,745 | 264,671 | 305,221 | 68% |
| 1000 | 189,107 | 294,963 | 284,862 | 66% |

## Allocation -- bytes/op (median across repeats, lower is better)

| driver | b1 off | b1 on | b100 off | b100 on | b1000 off | b1000 on |
| --- | --: | --: | --: | --: | --: | --: |
| pg-java-native | 2,648 | **6,577** | 2,114 | 1,609 | 2,114 | 1,609 |
| pg-java-compat | 2,680 | **6,560** | 2,133 | 1,609 | 2,138 | 1,609 |
| pgjdbc-42.7.4  | 800  | 800   | 574   | 551   | 574   | 551   |

## Findings that survive the noise

1. **Batch rewrite is a 2-3x throughput win for multi-row batches (>= 100 rows), for every
   driver.** pgjdbc 108K -> 304K at batch 100; pg-java-native 99K -> 207K; compat 105K -> 281K.
   This is the single biggest, most consistent effect in the sweep.

2. **Batch rewrite is a *net loss* at batch size 1 -- slower AND ~3x more allocation.** Turning
   rewrite on at batch=1 drops native 17.0K -> 14.1K ops/sec and *triples* bytes/op (2,648 ->
   6,577). Rewriting a one-row INSERT into an `unnest($1,$2,...)` array form adds array/message
   overhead with nothing to amortize it. **The rewrite should be gated on a minimum batch size**
   (pgjdbc's bytes/op barely moves at batch 1, so it effectively no-ops the rewrite there; pg-java
   does not, and pays for it). Good follow-up under N5.7 / the rewrite path.

3. **On the default pipelined path pg-java is competitive but not uniformly ahead.** It ranges
   from 70% (batch 10, its weakest point) to 131% (batch 1000) of pgjdbc. Run 004's "native beats
   pgjdbc on the default path" was a single-run artifact -- the honest read is *roughly at parity,
   batch-size dependent, inside the noise band* except the batch-10 dip which is consistently low.

4. **On the rewrite path, pgjdbc's multi-values rewrite scales better than pg-java's array
   rewrite.** pgjdbc reaches ~305K and holds it; pg-java-native tops out ~207K (66-68% of pgjdbc
   at batch >= 100). This reverses run 004 and is fairly consistent across repeats -- pgjdbc's
   `INSERT ... VALUES (..),(..),..` rewrite is genuinely faster at scale than pg-java's
   `unnest`-array rewrite.

5. **The allocation gap is unchanged and structural: ~3.7x (default) / ~2.9x (rewrite) more
   bytes/op than pgjdbc, at every batch size.** This is N5.7 and remains pg-java's clearest
   deficit.

6. **Rewrite collapses tail latency at large batches.** native batch-1000 p99: 49ms (off) ->
   28ms (on); pgjdbc: 59ms -> 23ms. Fewer round-trips per `executeBatch` shrink the closed-loop
   tail. (Absolute p99 at batch 500-1000 is tens of ms because 4 threads each hold a large batch.)

## Anomaly -- RESOLVED: it was measurement noise, not a driver difference

The run-003-era observation that **pg-java-compat-rw appeared faster than pg-java-native-rw at
batch >= 100** (e.g. batch 1000: compat 295K vs native 189K) was investigated and is **not real**.
Two independent lines of evidence:

1. **The code paths are provably identical.** The compat driver's `Driver.connect()` delegates
   straight to the native `PgDriver` and wraps the returned connection in a dynamic proxy
   (`PgConnections.wrap`). `prepareStatement(...)` falls through that proxy to the *unwrapped*
   native `PgPreparedStatement`, so the `addBatch`/`executeBatch` hot path is the **same object,
   same class** for both drivers. `reWriteBatchedInserts=true` is mapped to the exact string
   `rewriteBatchUsingArrays=on` that the native cell already passes, and every `PgConnectionConfig`
   default is identical (prepareThreshold=5, preparedStatementCacheQueries=256, extended mode,
   varchar stringtype, ...). The compat mapping table's default column is used only by
   `getPropertyInfo`, never injected into a live connection. There is no route by which compat can
   be architecturally faster -- if anything the proxy makes it marginally slower.

2. **With more repeats the ranking reverses.** A focused re-run at batch 1000, rewrite on,
   `--repeat 10` gave median throughput **native 241,873 >= pgjdbc 224,915 >= compat 210,157** --
   the opposite order from the 3-repeat sweep -- with per-cell spreads of **5.8x / 4.3x / 26x**
   (one pgjdbc repeat stalled to 12,705 ops/sec). The three medians sit well inside each other's
   noise band. The 3-repeat sweep simply sampled three points off a very noisy, downward-drifting
   curve and compat happened to land higher.

### Root cause of the noise: the write table is never truncated between repeats

`bench_ingest` (the batch-insert target) is `TRUNCATE`d **once per cell at `--setup`**
(`BenchCommand.resetWriteTable`), but the runner then executes warmup + all N measured repeats
**back-to-back with no reset in between** (`Runner.run`). So a single cell inserts on the order of
~20M rows into one ever-growing table (~240K rows/sec x 8s x 11 phases), and throughput **declines
within the cell** as it bloats -- native's 10 repeats ran 355K -> ... -> 61K/180K, clearly
drifting down with autovacuum/checkpoint stall spikes. This inflates variance enormously and
penalizes later repeats. It does **not** bias native vs compat (each cell truncates once at its own
setup), but it makes any single `--repeat`/long batch-insert number unreliable.

**Actionable harness fix (separate from the driver):** truncate the write table between measured
phases for write workloads (`usesWriteTable()`), or run write workloads count-bounded against a
fixed row budget, so repeated runs measure steady-state insert throughput instead of a bloat
decay curve. Until then, treat batch-insert/insert/returning/copy absolute numbers as noisy and
compare only medians across many repeats.

## Caveats

- Local Docker server, loopback; absolute ops/sec are machine/run specific and not comparable
  across runs (only within-run ratios are meaningful).
- High run-to-run variance (see the warning up top). 3x10s repeats reduce but do not eliminate it.
  For a publishable ranking, raise `--repeat` and `--duration`, and quiesce the host.
- ops = rows/sec (batch-insert counts each row), so throughput naturally rises with batch size
  until round-trip amortization saturates (~batch 100 here).

## Reproducing

```bash
./scripts/pg-docker.sh up
URL='jdbc:postgresql://localhost:5432/bench' DB_USER=bench DB_PASSWORD=bench \
  BATCH_SIZES="1 10 100 500 1000" REWRITES="off on" \
  DURATION=10s WARMUP=3s REPEAT=3 THREADS=4 ROWS=50000 \
  WORKLOAD=batch-insert RESULTS_DIR=results/sweep-005 \
  scripts/run-batch-sweep.sh
python3 scripts/aggregate-sweep.py results/sweep-005
./scripts/pg-docker.sh down
```

## What is next (from docs/plans/performance.md)

1. **Reset the write table between measured phases** (harness fix from the anomaly root-cause
   above) so `--repeat`/long batch-insert runs measure steady state, not a bloat decay curve.
   This is the prerequisite for trusting any future batch throughput ranking.
2. **Gate the array rewrite on a minimum batch size** so batch=1 stops regressing (finding 2).
3. **Allocation reduction (N5.7):** still the dominant structural gap (~3-4x bytes/op).
4. **Mixed-parameter batches:** extend the workload to batches that mix parameter types and values
   (not just uniform single-column inserts) to stress bind/encode paths the current uniform
   batch-insert does not -- the natural next benchmark.

(The run-003 "native-rw vs compat-rw anomaly" is resolved above -- it was measurement noise, not a
driver-code difference, so it is dropped from this list.)
