# Benchmark reports

Dated, append-only measurement reports. Each run measures **one change** (or
establishes one baseline) and its value is the before/after delta for that
change, not the absolute numbers -- so old runs are history, not stale copies
of the latest. Negative results are recorded deliberately (for example,
micro run 003's branchy ASCII fast path) so a failed idea is not re-tried.

How to read the series:

- **A run is not a rollup.** Run 015's tables only cover what run 015 measured;
  the current overall picture is summarized in `docs/plans/overall.md`.
- **Supersessions are explicit.** Macro run 002 supersedes run 001; run 006
  supersedes run 005's rankings (harness fix); run 015 supersedes run 014's
  compat cells (stale-jar harness bug, documented in 015). Micro run 002
  supersedes run 001; everything not re-listed in micro run 003 is unchanged
  from run 002.
- **Old names are the correct names.** Runs 001-007 and micro run 001 pre-date
  ADR-0022, so they name the old modules and packages (`pg-java-bench`,
  `com.jackdb.pgjava.*`); per ADR-0022 a dated measurement keeps the names it
  was measured under.
- **Raw CSVs are local-only.** The `results/benchmark/<timestamp>/` paths each
  run cites are gitignored working output on the box that ran it; the committed
  report is the durable record.

## Macro: pg-java vs pgjdbc (`scripts/benchmark.sh`, `postgresql-client-bench`)

| run | what it measured |
| --- | --- |
| [001](pgjava-vs-pgjdbc-001.md) | first baseline (superseded by 002) |
| [002](pgjava-vs-pgjdbc-002.md) | corrected baseline; the parity/batch/allocation gaps that shaped `plans/performance.md` |
| [003](pgjava-vs-pgjdbc-003.md) | batch pipelining |
| [004](pgjava-vs-pgjdbc-004.md) | batch rewrite on/off matrix |
| [005](pgjava-vs-pgjdbc-005.md) | batch-size sweep, repeated (rankings superseded by 006) |
| [006](pgjava-vs-pgjdbc-006.md) | default vs best, fixed harness |
| [007](pgjava-vs-pgjdbc-007.md) | full workload sweep + batch rewrite (first post-rename, post-materialization re-baseline) |
| [008](pgjava-vs-pgjdbc-008.md) | pipeline workloads + parse reuse |
| [009](pgjava-vs-pgjdbc-009.md) | named-statement pipeline cache + batch reuse |
| [010](pgjava-vs-pgjdbc-010.md) | binary timestamptz + write-side allocation |
| [011](pgjava-vs-pgjdbc-011.md) | multi-values rewrite SQL caching (null result, recorded) |
| [012](pgjava-vs-pgjdbc-012.md) | single-Sync multi-values batch execution |
| [013](pgjava-vs-pgjdbc-013.md) | write-through encoding recovers the multi-values allocation |
| [014](pgjava-vs-pgjdbc-014.md) | wide rows, NULL-heavy rows, a compat-layer finding (compat cells superseded by 015) |
| [015](pgjava-vs-pgjdbc-015.md) | compat result-set proxy removed; compat reads reach native allocation |

## Micro: deterministic bytes/op reference (`postgresql-client-bench-jmh`)

| run | what it measured |
| --- | --- |
| [001](micro-bytes-per-op-001.md) | first committed reference (superseded by 002) |
| [002](micro-bytes-per-op-002.md) | the tracked KPI: codec and framing paths |
| [003](micro-bytes-per-op-003.md) | audit items R8 (codec lookup) and R9 (text bind), extending 002 |
