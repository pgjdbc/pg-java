# pgjdbc compat: prioritized improvement backlog

> **Status (2026-07-25): largely worked through; kept for the root-cause analysis, not as a
> live worklist.** This backlog was derived from the 6,198/841 run. The suite now stands at
> **6,599 pass / 443 fail / 54 skip** across 146 files. Cross-referencing the tables below
> against the commit log, Tier 1 items 1-4 and Tier 2 items 8, 10, and 11 have landed
> (numeric/boolean coercion, compat `PGInterval`, `PGobject` round-trips, batch counts,
> `getObject` java.time targets, the DatabaseMetaData cluster -- 82 -> 9 -- and hstore).
> Items still showing failures in the current run are #9 SQLXML (`XmlTest`, 12) and the array
> binding tail (`ArrayTest`, 14). **The live cluster ranking is
> `compat-suites/pgjdbc/KNOWN-FAILURES.md`**, which is regenerated from each run; prefer it
> over the estimates here, which are upper bounds against a superseded baseline.

Derived from the `REL42.7.13` / PG16 compat run (baseline **6,198 pass / 841 fail / 54 skip**, 145 of
248 test files run). Failures were grouped by test class and their exception clusters traced to root causes
in `target/pgjdbc-suite-container/test-run.log`. Two levers: **(A)** behavior fixes that flip failing ->
passing in the running files (mostly zero surface), and **(B)** the *fixture floor* that unlocks excluded
files (harness + surface expansion).

Estimates are upper bounds from per-class fail counts; classes with mixed root causes won't clear fully, so
budget ~50-70% of the range per item. Clusters overlap (don't sum naively). Reachable across Tiers 1-2 is
roughly **+120-180 tests**.

Legend: Cplx / Risk = Lo/Med/Hi; Surface = None/Sm/Med/Lg (public/compat API growth, per ADR-0020).

## Tier 1 -- quick, high-confidence (small surface, low risk)

| # | Item | Est. +tests | Cplx | Risk | Surface | Root cause / evidence |
|---|------|--:|--|--|--|------|
| 1 | `getBoolean`/`getInt`/`getLong` string coercion to pgjdbc rules (`t/f/y/n/yes/no/1/0/on/off`, trimmed) | +12-20 | Lo | Lo | None | `PgResultSet.getBoolean` throws `cannot convert column N to boolean: YES` on metadata columns; 12 boolean + 16 long + 4 int "cannot convert" |
| 2 | Compat interval mapping: `interval` -> `org.postgresql.util.PGInterval`, not core `PgInterval` | +3-8 | Lo | Lo | None | `ClassCastException: PgInterval cannot be cast to PGInterval` x3 |
| 3 | `setObject`/`getObject` <-> `PGobject` for unknown/text types | +4-8 | Lo | Lo | Sm | `String cannot be cast to PGobject` x4 |
| 4 | Batch execute edge cases (counts, `SUCCESS_NO_INFO`, empty/large) | +4-6 | Lo-Med | Lo | None | `BatchExecuteTest` 6 |

## Tier 2 -- medium effort, big clusters

| # | Item | Est. +tests | Cplx | Risk | Surface | Root cause / evidence |
|---|------|--:|--|--|--|------|
| 5 | DataSource/PooledConnection null-property fix (numeric parse of a null on the pooled `PGConnection` proxy) | +25-45 | Med | Med | None | `NumberFormatException: Cannot parse null string` gates `ConnectionPoolTest` 21, `SimpleDataSource*` 14, `BaseDataSourceFailoverUrls` 5, part of `XADataSourceTest` |
| 6 | Array/List parameter binding in the failing path | +15-25 | Med | Med | None | `cannot bind a List parameter` -> `ArrayTest` 23, `TestReturningTest` 3 |
| 7 | Multi-command statement handling (route `;`-separated SQL to simple-query / split; don't `Parse`) | +15-22 | Med-Hi | Med | None | `cannot insert multiple commands into a prepared` -> `PreparedStatementTest` 17, `CursorFetchTest`, `ParameterMetaDataTest`, `ServerPreparedStmtTest` |
| 8 | `getObject` type coverage (remaining targets, `java.time` in `GetObject310Test`) | +10-19 | Med | Lo | None | `GetObjectTest` 13, `GetObject310Test` 6 |
| 9 | SQLXML `Source`/`Result` support (DOM/SAX/StAX/Stream) | +10-13 | Med-Hi | Lo | None | `XmlTest` 13; `String cannot be cast to SQLXML` |
| 10 | DatabaseMetaData correctness beyond #1 (columns/indexes/functions/generatedColumns) | +20-35 | Med-Hi | Med | None | `DatabaseMetaDataTest` 41 + `jdbc4.DatabaseMetaDataTest` 12 (mixed causes) |
| 11 | hstore type (codec + `Map`/`PGobject` mapping) | +5-8 | Med | Lo | Med | `HStoreTest` 5 |

## Tier 3 -- larger features (deferred; real surface / effort)

| # | Item | Est. +tests | Cplx | Risk | Surface |
|---|------|--:|--|--|--|
| 12 | CallableStatement / stored procedures (`{call}`, OUT params) | +25-35 | Hi | Med | Med |
| 13 | Updatable ResultSet (`updateRow`/`insertRow`/`deleteRow`, PK derivation) | +20-40 | Hi | Med | None |
| 14 | Large Object / Blob API (`lo_*`, `LargeObjectManager`) | +25-28 | Hi | Med | **Lg** |
| 15 | XA transactions (`PGXADataSource`, prepare/commit/recover) | +20-33 | Hi | Med | Med |
| 16 | Geometric types (`PGpoint`/`PGbox`/`PGpolygon`/...) | +7 | Med | Lo | **Med** |
| 17 | Timezone/timestamp edge cases | +7-12 | Med | **Med** | None |
| 18 | COPY completeness (`CopyManager`, `ByteStreamWriter`) | +6-19 | Med | Lo | Med |
| 19 | Composite types / Savepoints / GeneratedKeys (small independent) | +8-19 | Med | Lo | Sm |

## Tier 4 -- structural (coverage lever, not behavior)

| # | Item | Est. | Cplx | Risk | Surface |
|---|------|--|--|--|--|
| 20 | Fixture floor: pgjdbc-internal shims (`core.BaseConnection`, `jdbc.PgConnection`, `QueryExecutor`, `TypeInfo`, `Encoding`) to unlock excluded files | unlocks ~30-40 files | Hi | **Hi** | **Lg** |

## Sequencing

1. **Tier 1 (#1-4)** first -- cheap, isolated, ~zero downside.
2. **Tier 2 low-surface clusters** next: #5 (one bug gating ~40 tests), #6, #7 -- best bang-for-buck.
3. **Defer / decide deliberately:** #14/#16/#20 expand public API surface (product decisions per ADR-0020);
   #17 is the one with real regression risk elsewhere -- gate behind the temporal ITs.

Re-run the gate after landing items; the suite has known order-flake (`testSetFloatString`,
session-termination churn), so a small +/- on any single run is noise.
