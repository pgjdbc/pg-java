# Benchmark: pg-java vs pgjdbc (run 001)

**Superseded by [run 002](pgjava-vs-pgjdbc-002.md)**, which re-ran this baseline after the
compat batch-rewrite pass-through was fixed. Kept as the first data point.

First `pg-java-bench` comparison of pg-java against real pgjdbc. This is the initial
data point toward the N5 exit criterion ("a committed, reproducible benchmark report
shows parity-or-better on every measured path"). It measures the driver, not the
database, per `docs/plans/jdbc-bench-module.md`.

Date: 2026-07-05. Treat the sub-5% throughput deltas as noise (single measured phase,
no `--repeat`); the large gaps (batch, allocation) are far beyond noise and match the
plan's own predictions.

## Environment and method

- Tool: `pg-java-bench` (this repo), driver supplied externally, never bundled.
- Server: one shared `postgres:16` in Docker, benchmark-tuned
  (`-c fsync=off -c synchronous_commit=off -c full_page_writes=off -c shared_buffers=512MB`),
  db 16.11, reached over a mapped host port. All three drivers ran against the SAME server.
- Load: `--threads 4 --duration 5s --warmup 2s --rows 50000 --batch-size 100`, closed-loop.
- Drivers (each stamped with `--label`; note pg-java and pgjdbc both report the driver name
  "PostgreSQL JDBC Driver", so the label is what distinguishes them):
  - `pg-java-native` -- `com.jackdb.pgjava.jdbc.PgDriver`, this repo.
  - `pg-java-compat` -- `org.postgresql.Driver` from `pg-java-pgjdbc-compat`, this repo.
  - `pgjdbc-42.7.4` -- real pgjdbc 42.7.4.
- pg-java-native and pg-java-compat tracked each other within noise (compat delegates to
  native), so the tables below compare pg-java against pgjdbc; PG-specific COPY/notify
  workloads have no `org.postgresql.PGConnection` on the native driver and were run on the
  compat driver.

## Throughput (ops/sec, higher is better)

| Workload | pg-java-native | pg-java-compat | pgjdbc-42.7.4 | pg-java vs pgjdbc |
| --- | --: | --: | --: | :-- |
| select-1 | 62,238 | 61,803 | 63,159 | -1.5% (par) |
| select-rows (bulk decode) | 8,358,347 | 8,435,407 | 8,427,022 | -0.8% (par) |
| prepared | 59,420 | 60,089 | 61,486 | -3.3% |
| insert | 43,964 | 43,062 | 45,491 | -3.4% |
| returning | 41,012 | 41,572 | 43,565 | -5.9% |
| types (mixed decode) | 931,568 | 896,752 | 940,102 | -0.9% (par) |
| select-by-id (point lookup) | 48,984 | 50,241 | 54,100 | -9.5% |
| copy (compat) | n/a | 884,556 | 911,349 | -2.9% |
| copy-out (compat) | n/a | 4,053,127 | 3,927,531 | +3.2% (faster) |
| **batch-insert** | **44,590** | **43,729** | **477,163** | **-91% (10.9x slower)** |

Batch-insert with the array-rewrite escape hatches enabled (batch-insert only):

| Config | ops/sec | vs pg-java default |
| --- | --: | :-- |
| pg-java-compat `rewriteBatchUsingArrays=on` | 44,096 | no change (rewrite did not engage) |
| pgjdbc `reWriteBatchedInserts=true` | 861,057 | pgjdbc ~2x its own default; 19.5x pg-java |

## Allocation (bytes/op, lower is better)

The tool reports heap bytes allocated per op by the worker threads (HotSpot `ThreadMXBean`);
with driver-side work isolated this is effectively the driver's garbage per operation.

| Workload | pg-java | pgjdbc | pg-java penalty |
| --- | --: | --: | :-- |
| select-1 | 2,864 | 512 | 5.6x |
| insert | 3,640 | 552 | 6.6x |
| batch-insert | 3,780 | 574 | 6.6x |
| prepared | 3,232 | 536 | 6.0x |
| select-by-id | 4,077 | 807 | 5.1x |
| returning | 4,360 | 888 | 4.9x |
| types | 3,155 | 900 | 3.5x |
| copy-out | 128 | 56 | 2.3x |
| select-rows | 538 | 359 | 1.5x |
| copy | 937 | 866 | 1.1x (par) |

## Who is better at what

- **Parity on single round-trips.** pg-java is within ~1-6% of pgjdbc on select-1,
  select-rows, prepared, insert, types, and returning. The core protocol/decode path is
  competitive.
- **pg-java wins copy-out** (+3.2%) and is on par on copy (-2.9%) via the compat driver.
- **pgjdbc wins point lookups** (select-by-id, -9.5% for pg-java) -- likely linked to the
  allocation gap below.
- **pgjdbc wins batch writes decisively** (10.9x on default batch; 19.5x with
  `reWriteBatchedInserts`). pg-java's `executeBatch` does one round-trip per row while
  pgjdbc pipelines the whole batch behind a single Sync.
- **pgjdbc allocates far less** -- pg-java allocates 3-7x more bytes/op on every point
  query/write (about 2.9-4.4 KB/op vs 0.5-0.9 KB/op). Under sustained load this is real
  GC pressure.

## What to improve (priority order)

1. **Pipeline `executeBatch` (N5.2).** The biggest real-world gap, on the most common bulk
   path. Send all Bind/Execute then one Sync with a bounded in-flight window, preserving
   `BatchUpdateException` semantics. Target: close the ~11x batch gap.
2. **Fix the batch array-rewrite (N5.3 / ADR-0014).** `rewriteBatchUsingArrays=on` had zero
   effect through the compat driver. Verify the property is read through the compat -> core
   config path and that the rewriter actually engages for a plain 3-column INSERT
   (multi-arg `unnest`, 9.4+). Even the opt-in escape hatch currently does not help.
3. **Cut per-op allocation (N5.7).** Profile select-by-id and insert -- the 5-6x bytes/op
   gap points at ResultSet materialization, per-column decode, and parameter-bind churn.
   This likely also explains the ~9% select-by-id throughput deficit.

## Reproducing

Start one benchmark-tuned server, then run the three cells against it. The convenience
wrapper `scripts/run-pgjava-vs-pgjdbc.sh` does the reactor build, classpath assembly, and
all three cells:

```
URL='jdbc:postgresql://localhost:5544/bench' DB_USER=bench DB_PASSWORD=bench \
  PGJDBC_JAR=/path/to/postgresql-42.7.4.jar \
  WORKLOAD='select-1,select-rows,select-by-id,prepared,insert,batch-insert,returning,types,copy,copy-out' \
  DURATION=5s WARMUP=2s THREADS=4 ROWS=50000 OUTPUT=csv \
  scripts/run-pgjava-vs-pgjdbc.sh
```

For publication-grade numbers use `--repeat 5` and report the median, on a quiet machine
with a local server (a Docker Desktop VM network hop can swamp the driver overhead).

## Caveats

- Single 5s measured phase per workload (no `--repeat`); sub-5% throughput deltas are within
  run-to-run noise. The batch (10-20x) and allocation (3-7x) gaps are deterministic or far
  beyond noise.
- `baseline-rtt` was reported around 5 ms, an artifact of the first-connection probe; the
  steady-state per-op latencies (select-1 mean ~64 us) reflect the real sub-millisecond
  localhost round-trip.
- One server image (PG 16), one driver version (pgjdbc 42.7.4), one host. A fuller matrix
  (server versions x driver versions, virtual-thread high-concurrency) is future work.
