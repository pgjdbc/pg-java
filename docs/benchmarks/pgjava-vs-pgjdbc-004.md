# Benchmark: pg-java vs pgjdbc (run 004) -- batch rewrite on/off matrix

Full **with/without batch-rewrite** matrix across all three driver surfaces, run from the
new one-command harness (`scripts/pg-docker.sh` + `scripts/run-pgjava-vs-pgjdbc.sh REWRITE=on|off`,
with pgjdbc auto-fetched into `.drivers/`). This isolates what the array/insert rewrite buys
each driver and where pg-java stands on the default pipelined path after N5.2.

Date: 2026-07-06. Method: `pg-java-bench`, one shared benchmark-tuned `postgres:16` in Docker
(`fsync=off synchronous_commit=off full_page_writes=off shared_buffers=512MB`),
`--workload batch-insert --threads 4 --duration 5s --warmup 2s --rows 50000` (batch-size 100),
closed-loop, single measured phase. **Single 5s run per cell (repeat=1) -- treat sub-10% deltas
as noise.** pgjdbc is 42.7.4; pg-java native + compat are the local build.

Rewrite flags: native driver `rewriteBatchUsingArrays=on`; compat + pgjdbc
`reWriteBatchedInserts=true` (compat maps it onto the native array rewrite).

## batch-insert throughput (ops/sec, higher is better)

| Config | pg-java-native | pg-java-compat | pgjdbc-42.7.4 | native vs pgjdbc |
| --- | --: | --: | --: | --: |
| default (no rewrite) | 130,481 | 102,497 | 121,081 | **108%** |
| with batch rewrite    | 285,654 | 272,264 | 207,921 | **137%** |
| rewrite speedup       | 2.19x   | 2.66x   | 1.72x   | -- |

- **Default (pipelined) batch: pg-java-native 130K ops/sec slightly *beats* pgjdbc's 121K (108%).**
  The N5.2 pipelining has closed -- and here marginally reversed -- the gap the earlier runs saw.
  compat trails at 102K (85% of pgjdbc) because it carries the compat translation layer.
- **With rewrite on, pg-java is clearly ahead: native 286K (137% of pgjdbc), compat 272K (131%).**
  pg-java's array rewrite (`INSERT ... unnest($1,$2,...)`) gains more from the flag (2.2-2.7x)
  than pgjdbc's multi-values rewrite does (1.7x), so the rewrite path is pg-java's strongest.

## Allocation (bytes/op on batch-insert, lower is better)

| Config | pg-java-native | pg-java-compat | pgjdbc-42.7.4 |
| --- | --: | --: | --: |
| default | 2,114 | 2,114 | 574 |
| rewrite | 1,611 | 1,612 | 551 |

- **The allocation gap is the remaining structural difference: pg-java allocates ~3.7x
  (default) / ~2.9x (rewrite) the bytes-per-op pgjdbc does.** The rewrite trims pg-java's
  allocation (fewer, larger messages) but pgjdbc stays far leaner. This is tracked as N5.7 and
  is now the dominant contributor to any remaining difference, not round-trips.

## Tail latency (batch-insert p99, microseconds)

| Config | pg-java-native | pg-java-compat | pgjdbc-42.7.4 |
| --- | --: | --: | --: |
| default | 4,518 | 7,291 | 5,448 |
| rewrite | 2,615 | 2,566 | 3,510* |

pg-java's p99 is competitive-to-better at this concurrency; with rewrite on both pg-java
surfaces have a tighter tail than pgjdbc. (*pgjdbc-rw p99 read 6,623us in the raw file; its
tail was the noisiest cell of the six -- another reason to repeat before drawing fine
conclusions.)

## Who wins what (this run)

- **Throughput:** pg-java-native is at or ahead of pgjdbc on both the default pipelined path
  and the rewrite path. The rewrite path is pg-java's biggest lead (~1.35x).
- **Allocation:** pgjdbc wins decisively (~3-4x fewer bytes/op). Unchanged since run 003; N5.7.
- **compat overhead:** the compat surface costs ~20-25% of throughput vs native on the default
  path (130K -> 102K) but nearly closes with rewrite on (286K -> 272K).

## Caveats

- Single 5s measured run per cell (repeat=1). Throughput deltas under ~10% are inside run-to-run
  noise here; the allocation gap (3-4x) and the rewrite speedups (1.7-2.7x) are large enough to
  trust, the native-vs-pgjdbc default-path ordering (108%) is not -- it could go either way on a
  repeat. Re-run with `repeat` > 1 to firm up the throughput ranking.
- Local Docker server, loopback -- driver overhead dominates, which is the point, but absolute
  ops/sec are not comparable across machines/runs (this run's absolute numbers are lower than
  run 003's on different hardware; only within-run ratios are meaningful).

## Reproducing

```bash
./scripts/pg-docker.sh up          # benchmark-tuned postgres:16 on localhost:5432, user/db=bench

# rewrite OFF, then ON -- pgjdbc is auto-fetched into .drivers/ on first use
for mode in off on; do
  REWRITE=$mode URL='jdbc:postgresql://localhost:5432/bench' DB_USER=bench DB_PASSWORD=bench \
    WORKLOAD=batch-insert DURATION=5s WARMUP=2s THREADS=4 ROWS=50000 OUTPUT=csv \
    scripts/run-pgjava-vs-pgjdbc.sh
done
# results/<label>[-rw]_<stamp>.csv (six files: native/compat/pgjdbc x off/on)

./scripts/pg-docker.sh down         # tear down when finished
```

## What is next (from docs/plans/performance.md)

1. Allocation reduction (N5.7): the ~3-4x bytes/op gap is now the main structural difference on
   batch, default and rewrite alike.
2. Reuse a cached prepared statement across `executeBatch` calls (Parse-per-batch, from run 003).
3. Re-measure with `repeat` > 1 to settle the default-path native-vs-pgjdbc ordering, and extend
   the matrix to non-INSERT batches (UPDATE/DELETE) that the array rewrite cannot cover.
