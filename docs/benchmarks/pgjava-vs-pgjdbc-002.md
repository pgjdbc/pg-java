# Benchmark: pg-java vs pgjdbc (run 002)

Re-run after fixing the compat batch-rewrite pass-through (commit
`compat: map reWriteBatchedInserts onto pg-java's batch array-rewrite`). Supersedes
`pgjava-vs-pgjdbc-001.md`; the default-config numbers are unchanged within noise, and the
new result is that pg-java now reaches **batch parity** with pgjdbc once the (now-working)
rewrite knob is set.

Date: 2026-07-05. Same method as run 001: `pg-java-bench`, one shared benchmark-tuned
`postgres:16` in Docker (fsync/synchronous_commit/full_page_writes off, shared_buffers 512MB),
`--threads 4 --duration 5s --warmup 2s --rows 50000 --batch-size 100`, closed-loop, single
measured phase. Drivers: `pg-java-native`, `pg-java-compat`, and real `pgjdbc-42.7.4`, each
supplied externally and stamped with `--label`. Treat sub-5% deltas as noise.

## What changed since run 001

Run 001 found pg-java's `rewriteBatchUsingArrays` had no effect through the compat driver.
Root cause: the compat driver's property translator drops any name not in its pgjdbc mapping
table, so the pg-java-native property was discarded, and pgjdbc's own `reWriteBatchedInserts`
was marked UNSUPPORTED (also dropped). The rewriter itself works -- the native driver goes
from 44K to ~850K ops/sec on batch-insert with `rewriteBatchUsingArrays=on`. The fix maps
pgjdbc's `reWriteBatchedInserts=true` onto pg-java's `rewriteBatchUsingArrays=on`, so a
drop-in app gets the rewrite.

## Throughput, default config (ops/sec, higher is better)

| Workload | pg-java-native | pg-java-compat | pgjdbc-42.7.4 | pg-java vs pgjdbc |
| --- | --: | --: | --: | :-- |
| select-1 | 60,708 | 60,839 | 62,760 | -3.1% |
| select-rows | 7,940,143 | 8,428,635 | 8,439,375 | -0.1% (compat; native low = noise) |
| select-by-id | 50,839 | 49,757 | 54,366 | -7.5% |
| prepared | 59,135 | 58,853 | 61,865 | -4.5% |
| insert | 43,986 | 43,904 | 45,311 | -3.0% |
| returning | 40,793 | 41,512 | 43,542 | -5.5% |
| types | 919,419 | 891,393 | 956,340 | -3.9% |
| copy (compat) | n/a | 917,829 | 916,034 | +0.2% (par) |
| copy-out (compat) | n/a | 4,008,561 | 3,955,909 | +1.3% (faster) |
| **batch-insert (no rewrite)** | **44,220** | **44,398** | **484,314** | **-90.8% (10.9x slower)** |

## Batch-insert with the rewrite enabled (ops/sec)

| Config | ops/sec | vs pgjdbc-with-rewrite |
| --- | --: | :-- |
| pg-java-native `rewriteBatchUsingArrays=on` | ~850,000 | ~par |
| **pg-java-compat `reWriteBatchedInserts=true`** (the fix) | **838,197** | **-2.4% (parity)** |
| pgjdbc `reWriteBatchedInserts=true` | 858,976 | -- |

Before the fix, compat with the rewrite knob was 44K (dropped); now it is 838K, a 19x jump,
on par with pgjdbc's 859K.

## Allocation (bytes/op, lower is better) -- unchanged from run 001

| Workload | pg-java | pgjdbc | pg-java penalty |
| --- | --: | --: | :-- |
| select-1 | 2,864 | 512 | 5.6x |
| insert | 3,648 | 552 | 6.6x |
| batch-insert | 3,788 | 574 | 6.6x |
| prepared | 3,232 | 536 | 6.0x |
| select-by-id | 4,061 | 807 | 5.0x |
| returning | 4,368 | 888 | 4.9x |
| types | 3,241 | 899 | 3.6x |
| copy-out | 128 | 56 | 2.3x |
| select-rows | 538 | 359 | 1.5x |
| copy | 937 | 866 | 1.1x (par) |

## Who is better at what

- **Parity on single round-trips and COPY** (within ~1-7%), as in run 001. pg-java is
  slightly faster on copy-out.
- **Batch writes: two separate stories.**
  - *With the rewrite* (`reWriteBatchedInserts=true`): pg-java is now at **parity** (838K vs
    859K). This is what the fix unlocked.
  - *Default (no rewrite)*: pgjdbc is still **10.9x faster** (484K vs 44K). Note pgjdbc's
    default batch is already fast because pgjdbc **pipelines** the batch (many Bind/Execute,
    one Sync) even without a rewrite, whereas pg-java's default `executeBatch` does one full
    round-trip per row. So pg-java currently depends entirely on the array-rewrite to be
    competitive on batches -- and the rewrite only handles single-row INSERTs, so a batched
    UPDATE/DELETE (or an INSERT the rewriter declines) still runs one round-trip per row.
- **pgjdbc allocates 3-7x less per op** on every point query/write -- unchanged.

## What to improve (updated priority order)

1. **Pipeline the general `executeBatch` (N5.2).** The rewrite fixes INSERT batches, but any
   batch the array-rewriter does not handle still pays one round-trip per row (10x). Pipeline
   the extended-protocol messages behind a single Sync with a bounded in-flight window,
   preserving `BatchUpdateException`. This closes the gap for the batches the rewrite misses.
2. **Cut per-op allocation (N5.7).** The 3-7x bytes/op gap on point queries/writes is the
   clearest remaining deficit; profile select-by-id and insert (ResultSet materialization,
   per-column decode, parameter-bind churn). Likely also explains the ~7% select-by-id
   throughput deficit.
3. (Done) The compat batch-rewrite pass-through is fixed; `reWriteBatchedInserts=true` now
   engages pg-java's array rewrite and reaches batch parity.

## Reproducing

As run 001, plus the rewrite comparison:

```
# default suite, one cell per driver against a shared server (see run 001 recipe)
# batch parity with the rewrite:
java -jar pg-java-bench/target/pg-java-bench.jar --driver-jar <compat-cp> \
  --driver-class org.postgresql.Driver --prop reWriteBatchedInserts=true \
  --url 'jdbc:postgresql://localhost:5544/bench' --user bench --password bench \
  --label pg-java-compat-rw --workload batch-insert --setup --rows 50000 \
  --threads 4 --duration 5s --warmup 2s
```

## Caveats

Single 5s phase per workload (no `--repeat`); sub-5% deltas are noise (e.g. native
select-rows read low this run). Batch (10x) and allocation (3-7x) gaps are far beyond noise.
One server image (PG 16), one pgjdbc version (42.7.4), one host.
