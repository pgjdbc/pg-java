# Benchmark: pg-java vs pgjdbc (run 014) -- wide rows, NULL-heavy rows, and a compat-layer finding

**Compat cells superseded by [run 015](pgjava-vs-pgjdbc-015.md)**: they were measured against a
stale jar (the harness bug is documented in 015). The native cells and the two new workloads
stand as measured.

Two workloads the suite never had (`wide-row`, `null-heavy`, added this run) plus `select-rows` and
`batch-insert` as controls. The question they answer: everything measured before reads four to nine
columns per row, which is where a driver's column-lookup strategy, row reuse and lazy decode barely
register. Wide and sparse rows are where those choices show, and both are ordinary shapes -- a
`SELECT *`, an ORM projection, an outer join, an optional-attribute schema.

Date: 2026-07-28. PostgreSQL 17 (Docker), JVM 21, `--threads 4 --rows 2000`, 3 repeats.
pgjdbc **42.7.13**; pg-java native + compat are the local build (`8d3e826`).

## Read this run's allocation, not its throughput

This box cannot produce trustworthy throughput numbers, and this run demonstrates it rather than
asserting it. The same four workloads were run twice, minutes apart, identical build and settings:

| workload | throughput, run A | throughput, run B | allocation, run A | allocation, run B |
| --- | --: | --: | --: | --: |
| `select-rows` compat | 1,975,014 | 346,934 | 512 | 512 |
| `wide-row` native | 244,176 | 148,316 | 1,884 | 1,884 |
| `null-heavy` compat | 1,276,404 | 931,434 | 662 | 662 |
| `batch-insert` native | 113,630 | 112,257 | 646 | 646 |

**Every allocation figure is byte-identical across the two runs; throughput moved by up to 5.7x.**
A first pass also produced `types` native at 45,028 ops/s (13% of pgjdbc) which did not survive
re-running in isolation -- it came back at 259,995 (83%), in line with the 99-107% every earlier run
recorded. That number is not reported below because it was an artifact of load, not a property of
the driver.

So: allocation is counted, not sampled, and is the axis this run reports. It is the same policy
`micro-bytes-per-op-001.md` already applies to ns/op, for the same reason.

## Allocation (bytes/op, median across repeats; lower is better)

| workload | native | compat | pgjdbc | native/pgjdbc | compat/pgjdbc |
| --- | --: | --: | --: | --: | --: |
| `select-rows` (4 cols) | 377 | 512 | 359 | 105% | 143% |
| `wide-row` (48 cols) | **1,884** | 3,401 | 2,553 | **74%** | 133% |
| `null-heavy` (16 cols, 3/4 NULL) | **217** | 662 | 217 | **100%** | 305% |
| `batch-insert` (default) | 646 | 774 | 574 | 113% | 135% |

### The native read path wins on wide rows

`wide-row` is the first workload in the suite where pg-java allocates **less** than pgjdbc: 1,884 vs
2,553 bytes/op, a 26% reduction. It is also the workload built to expose exactly the read-side reuse
work (cached codec context, reused row, O(1) column lookup, lazy per-getter decode). At four columns
that machinery is invisible -- `select-rows` is 105%, i.e. par -- and at 48 columns it is worth a
quarter of the allocation. The per-column costs are where the difference lives, and nothing in the
suite had been shaped to show it.

### NULL decoding is already at parity

`null-heavy` puts native at 217 bytes/op against pgjdbc's 217 -- exact parity, on a path no earlier
workload touched at all. A NULL is a -1 length on the wire with no codec call and no boxed result,
and both drivers treat it that way. Worth knowing precisely because it is now measured rather than
assumed.

## The finding: the compat layer allocates per JDBC call

The compat column is 133-143% of pgjdbc on the read workloads and **305% on `null-heavy`**, where
native is at parity. Since native and compat share the whole core read path, that spread is entirely
the JDBC-compat adapter, and it scales with the number of JDBC calls rather than with the data:

| workload | JDBC calls per row | compat/pgjdbc allocation |
| --- | --: | --: |
| `select-rows` | 4 | 143% |
| `wide-row` | 48 | 133% |
| `null-heavy` | 32 (16 `getInt` + 16 `wasNull`) | 305% |

`null-heavy` is the extreme because its rows carry almost no data -- 217 bytes of real work -- so the
per-call overhead is nearly the whole number.

The cause is structural: `PgResultSets`, `CompatStatements` and `CompatConnections` each wrap their
delegate in a **JDK dynamic proxy**. Every call through one allocates an `Object[]` for the
arguments and boxes the primitive column index, so the cost is per JDBC method call and invisible to
any workload that reads few columns. `PgResultSet.readInt` itself is allocation-free (it uses
`getIntPrimitive`, no boxing), which is why the native cell is at parity -- the overhead is entirely
in the proxy hop.

Recorded in `docs/follow-up.md`; fixing it means replacing the proxies with generated or
hand-written delegates, which is a real piece of work and not a tuning change.

## Method

```sh
PG_PORT=55452 URL="jdbc:postgresql://localhost:55452/bench?sslmode=disable" \
  WORKLOAD="wide-row,null-heavy,select-rows" \
  SURVEY_REPEAT=3 SURVEY_DURATION=5s THREADS=4 ROWS=2000 \
  scripts/benchmark.sh
```

Raw CSVs: `results/benchmark/20260728-104550/`, `20260728-110337/`, `20260728-110803/`.
