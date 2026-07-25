# postgresql-client-bench

A driver-agnostic, pgbench-style JDBC benchmark that measures the **driver**, not
the database. Every workload is shaped so driver-side work (protocol encode/decode,
statement prep, parameter binding, ResultSet materialization, type marshalling, batch
assembly) dominates the measured time while the server does as little as possible.

The JDBC driver under test is **never bundled**. You always supply it externally, so
the same build benchmarks pg-java (native or pgjdbc-compat) or real pgjdbc, whichever
you drop in. This is the macro / real-workload complement to the JMH micro-benchmarks
(plan N5.1) and the vehicle for the N5 "reproducible benchmark report" exit criterion.

This module is **build-only and not published**.

## Build

```
mvn -pl postgresql-client-bench -am package
```

produces `postgresql-client-bench/target/postgresql-client-bench.jar` (the driver is NOT included).

## Running

`java -jar` ignores `-cp`, so provide the driver one of two ways.

### 1. Driver on the classpath

```
java -cp "postgresql-client-bench/target/postgresql-client-bench.jar:/path/to/postgresql-42.7.4.jar" \
  org.postgresql.client.bench.Main \
  --url 'jdbc:postgresql://localhost:5432/bench' --user bench --password bench \
  --label pgjdbc-42.7.4 --workload all --threads 8 --duration 30s --warmup 5s
```

### 2. Driver loaded dynamically with --driver-jar

```
java -jar postgresql-client-bench/target/postgresql-client-bench.jar \
  --driver-jar /path/to/postgresql-42.7.4.jar \
  --url 'jdbc:postgresql://localhost/bench' --user bench --password bench \
  --label pgjdbc-42.7.4 --workload select-rows,batch-insert --duration 30s
```

Pass several jars (a driver plus its dependencies) separated by the platform path
separator (`:` on Unix, `;` on Windows) or a comma.

### Managed PostgreSQL via Docker

```
java -jar postgresql-client-bench/target/postgresql-client-bench.jar \
  --driver-jar /path/to/postgresql-42.7.4.jar --pg 16 \
  --workload select-1,insert --duration 5s --warmup 2s
```

`--pg` starts a disposable, benchmark-tuned PostgreSQL (fsync/synchronous_commit off)
via Testcontainers, runs against it, and tears it down. `--pg` and `--url` are mutually
exclusive.

## Which driver, and which workloads

| Driver | How to point at it | Workloads |
| --- | --- | --- |
| real pgjdbc | its jar; `jdbc:postgresql://...` | all |
| pg-java native (`org.postgresql.client.jdbc.PgDriver`) | the pg-java runtime jar set; `jdbc:postgresql://...` | generic JDBC only (no `org.postgresql.PGConnection`, so `copy`/`copy-out`/`listen-notify` are skipped) |
| pg-java pgjdbc-compat (`org.postgresql.Driver`) | the compat jar set; `--driver-class org.postgresql.Driver` | all (COPY/notify reached reflectively through `org.postgresql.PGConnection`) |

Because pg-java-compat reports the pgjdbc-identical driver name "PostgreSQL JDBC Driver",
always pass `--label` (e.g. `pg-java-compat`, `pgjdbc-42.7.4`) so the report cell is
unambiguous. When both `org.postgresql.Driver`s are on the classpath the JDBC arbitration
is undefined (ADR-0015) -- scope `--driver-jar` to a single driver and/or set
`--driver-class`.

## Virtual threads

`--virtual-threads` runs the workers on virtual threads. Combined with a high `--threads`
count it exercises the high-concurrency, non-pinning scenario that is pg-java's headline
advantage (plan N5.1). The connection model is one connection per worker, so a large
virtual-thread run needs a server (and pooler) that allows that many connections.

## Output

`--output table` (default, human), `json`, or `csv`. Latencies are microseconds
(mean/p50/p90/p99/p99.9/max); throughput is ops/sec; **bytes/op** is heap allocated per
op (HotSpot `ThreadMXBean`; often a sharper driver discriminator than latency). Each
report records the JVM, `--label`, sanitized URL, driver name+version and db
product+version (from `DatabaseMetaData`), thread/connection counts, run mode, warmup,
and a baseline round-trip time. Use `--repeat 5` and report the median for publishable
numbers; a per-workload spread above ~5% means the environment is too noisy.

The tool exits non-zero if any selected workload produced zero ops or failed more than
half its attempts, so scripted matrices notice a bad cell.

## Comparing pg-java vs pgjdbc

`scripts/run-pgjava-vs-pgjdbc.sh` builds the reactor, assembles the pg-java native and
compat runtime classpaths, and runs the suite against one shared server as three labelled
cells (`pg-java-native`, `pg-java-compat`, and `pgjdbc` when `PGJDBC_JAR` is set), writing
one result file per cell:

```
URL='jdbc:postgresql://localhost:5432/bench' DB_USER=bench DB_PASSWORD=bench \
  PGJDBC_JAR=/path/to/postgresql-42.7.4.jar \
  scripts/run-pgjava-vs-pgjdbc.sh
```

The `pg-java-native` cell runs the generic-JDBC workloads; the PG-specific
copy/copy-out/listen-notify workloads have no `org.postgresql.PGConnection` there and are
reported as errored (run them against `pg-java-compat`). Requires network on the first run
(Maven resolves plugins and the dependency tree) and a local server.

See `docs/plans/jdbc-bench-module.md` for the full design and the workload catalog.
