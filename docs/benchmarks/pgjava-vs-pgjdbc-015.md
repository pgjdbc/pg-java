# Benchmark: pg-java vs pgjdbc (run 015) -- the compat layer stops paying per JDBC call

Run 014 found the compat layer at 305% of pgjdbc's allocation on a NULL-heavy read where the native
driver underneath was at exact parity, and attributed it to the JDK dynamic proxies the compat
wrappers are built from. This run fixes that and measures the result.

It also corrects run 014, which measured a **stale compat driver** -- see "A harness bug" below.

Date: 2026-07-28. PostgreSQL 16 (Docker), JVM 21, `--threads 4 --rows 2000`, 3 repeats.
pgjdbc **42.7.13**; pg-java native + compat are the local build (`39fdd5a`).

## The change

`PgResultSets.wrap` returned a `java.lang.reflect.Proxy`. A proxy allocates an `Object[]` for the
arguments of every call and boxes each primitive one, so its cost is **per JDBC call** -- and on a
result set that is one call per column per row. It replaced it with `CompatResultSet`, a written-out
class whose delegating methods are generated from `java.sql.ResultSet` (so they cannot drift) and
whose few pgjdbc-shaped reads are grouped at the top.

## Result: allocation (bytes/op, median across repeats)

Same box, same run, proxy vs written-out class, nothing else changed:

| workload | proxy | **direct** | pgjdbc | compat/pgjdbc |
| --- | --: | --: | --: | --: |
| `null-heavy` (16 cols, 3/4 NULL) | 662 | **217** | 217 | 305% -> **100%** |
| `wide-row` (48 cols) | 3,401 | **1,884** | 2,553 | 133% -> **74%** |
| `types` (9 cols, mixed) | 1,296 | **1,006** | 879 | 147% -> **115%** |
| `select-rows` (4 cols) | 512 | **377** | 359 | 142% -> **105%** |
| `batch-insert` (default) | 742 | 742 | 574 | 129% (unchanged) |

**The compat layer now allocates exactly what the native driver does on every read workload** --
217/217, 1,884/1,884, 377/377 -- because after the proxy is gone there is nothing between them but a
virtual call. On wide rows both are 26% below pgjdbc.

The gradient across the four read workloads is the proxy's signature: the saving scales with calls
per row (4 columns -> 26% less, 48 columns -> 45% less, and `null-heavy`'s 32 calls over almost no
data -> 67% less). `batch-insert` is unchanged because it reads no columns; its 129% is the
*Statement* proxy, which this change does not touch.

## A harness bug: run 014's compat numbers were stale

Applying the fix appeared to change nothing -- the benchmark reported an identical 662 bytes/op. It
was not the fix. `scripts/run-pgjava-vs-pgjdbc.sh` built the driver classpaths with

```sh
ls <module>/target/<module>-*.jar | grep -v sources | grep -v javadoc | head -1
```

The compat suites build an **uber jar** into the same `target/`, and `...-SNAPSHOT-uber.jar` sorts
before `...-SNAPSHOT.jar` (`-` is 0x2D, `.` is 0x2E), so `head -1` picked it. The compat cell had
been running a jar nine hours old.

Fixed in `86d8549`: the classifier artifacts are excluded explicitly and a missing jar is a loud
failure rather than whatever `ls` returns first. The failure mode is the bad one -- a silently wrong
measurement, with no signal that anything is off -- so it is worth stating plainly that **any earlier
run made while an uber jar was present may have measured a stale compat cell**. The native and
pgjdbc cells were never affected (no uber jar exists for those).

Run 014's *native* and *pgjdbc* figures stand. Its compat figures are superseded by the table above;
its diagnosis of the cause turned out to be right, which only became visible once the harness was
measuring the code under test.

## Method

```sh
PG_PORT=55454 URL="jdbc:postgresql://localhost:55454/bench?sslmode=disable" \
  WORKLOAD="wide-row,null-heavy,select-rows,types" \
  SURVEY_REPEAT=3 SURVEY_DURATION=5s THREADS=4 ROWS=2000 \
  scripts/benchmark.sh
```

Throughput is not reported, for the reason run 014 documents: on this box it moved up to 5.7x
between runs of an identical build while every allocation figure stayed byte-identical.

Raw CSVs: `results/benchmark/20260728-114403/` (fixed), `20260728-115851/` (proxy control).
