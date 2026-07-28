# Known failures against the pgjdbc suite (REL42.7.13 / PG16)

Current measured state (2026-07-28): **7331 testcases -> 6851 passed / 424
failed** across 164 runnable files, 84 excluded (93.5% passing). The original
honest baseline was 5770/1269/54 over a narrower measured set.

The excluded classes are accounted for in
[EXCLUDED-CLASSES.md](EXCLUDED-CLASSES.md): an excluded class cannot fail, so
whatever behavior they cover is outside the 424 above and must not be read as
passing.

**The per-cluster table below is from the 2026-07-25 run** (7096 -> 6599/443/54
over 146 runnable files, 102 excluded). It has not been recomputed since the
excluded-class burn-down moved 18 files and 235 testcases from invisible to
measured, so read it as a ranking of where the failures were, not as a current
count -- the totals above are the current ones. `docs/plans/overall.md` (N4.7)
carries the running record.

Remaining clusters, ranked, with movement since 2026-07-22:

| cluster | 2026-07-22 | 2026-07-25 | note |
| --- | --: | --: | --- |
| `PreparedStatementTest` (jdbc2+jdbc42) | 59 | 47 | mixed triage |
| Blob/Clob (`Blob`, `Jdbc3Blob`, `Jdbc4Blob`) | 36 | 37 | needs LO-backed Blob/Clob (N4.7) |
| batch (`BatchExecute`, `BatchDeadlock`, `BatchedInsertReWrite`) | -- | 26 | tail of a 194 cluster |
| `Jdbc3CallableStatementTest` | 24 | 23 | gated on N3.9 (CALL/INOUT) |
| `ResultSetTest` (jdbc2+jdbc3) | 57 | 21 | mixed triage |
| `PreparedStatement64KBindsTest` | 18 | 18 | >64K binds |
| `UpdateableResultTest` | 16 | 16 | gated on N8.2 |
| `XADataSourceTest` | 15 | 15 | XA/pool lifecycle |
| `ArrayTest` (all) | -- | 14 | |
| `ByteStreamWriterTest` | 13 | 13 | pgjdbc-internal API; probably exclude, not fix |
| `XmlTest` | -- | 12 | |
| `DatabaseMetaDataTest` (all) | 62 | 9 | metadata fixes essentially closed it |
| long tail outside the above | -- | 192 | |

The split that matters: `PreparedStatementTest`, `ResultSetTest`,
`DatabaseMetaData`, and the batch residue **move whenever attention lands on
them**, while Blob/Clob, CallableStatement, 64K binds, UpdateableResult,
XADataSource, and ByteStreamWriter have not moved at all since 2026-07-22
because each is gated on a milestone rather than on triage. Spend triage time on
the first group only.

The gate fails only on NEW failures, so every fix below shows up as a tracked
improvement and a baseline refresh locks it in. The cluster narratives below
date from the original baseline; their counts shrink as fixes land but the
groupings remain the map.

The java.time setObject path landed next and cleared most of the SetObject310
cluster (14 tests, e.g. testSetLocalDateTime/testSetOffsetDateTime and the
infinity cases); 4 SetObject310 cases remain in the long tail. The headline
counts stamp the run that produced this baseline (5770/1269/54); two of those
1269 failures -- `MiscTest.singleThreadCancel()` and
`PreparedStatementTest.testSetFloatString()` -- are held OUT of the gated
`failed` set (so the list carries 1267) because they flip run-to-run and are
under investigation: keeping them out of the baseline makes the gate flag them
as regressions if they recur, instead of silently expecting them to fail.

Refcursor support landed 2026-07-10 and cleared the single largest cluster:
`getObject()` on a `refcursor` OUT parameter now returns a `ResultSet` that
FETCHes the server-side cursor (materialized at execute time so it survives a
commit), turning 1544 failures into passes (RefCursorFetchTest + RefCursorTest +
Jdbc42CallableStatementTest.testGetResultSetWithoutArg). The one refcursor test
still failing is `SimpleJdbc42Test.testSupportsRefCursors()`, a
`DatabaseMetaData.supportsRefCursors()` capability claim, not the fetch path.

History note: runs before 2026-07-09 reported zero failures because the test
JVM was silently running real pgjdbc's classes (the classpath swap did not
reach the Test task). The driver-identity guard now proves the swap statically
and from inside the test JVM on every run; only compile-side data from those
earlier runs (classification, exclusions, runnable-file counts) was valid.

## Failure clusters, ranked by size

| cluster (tests) | example | verdict |
| --- | --- | --- |
| BatchFailureTest (160) + BatchExecuteTest (34) | `run()[...]` | **Fix next.** Batch semantics: per-statement update counts and `BatchUpdateException`/`EXECUTE_FAILED` arrays on partial failure differ from pgjdbc. |
| QuotationTest (144) | `bindInTheMiddle()` | **Investigate.** Quoting/escaping matrix; likely a lexer or parameter-splice difference. |
| DatabaseMetaDataTest (82) | various | **Mixed.** Metadata fidelity: expect a blend of quick fixes and documented divergences. |
| DateTest (96) | `testSetDate()` | **Investigate.** Date round-trips; binaryMode=FORCE cases now actually run, so binary date codec paths are newly exercised. |
| PreparedStatementTest (56), ResultSetTest (56) | various | **Mixed.** Core JDBC behavior diffs, triage one by one. |
| ArrayTest (46), PGObjectGet/SetTest (78) | various | **Fix candidates.** getObject/setObject type mappings for compat value types (PGmoney, geometric, arrays of them). |
| XADataSourceTest (33), ConnectionPoolTest (21) | various | **Investigate.** Pool/XA lifecycle semantics against the native delegates. |
| AdaptiveFetchSizeTest and friends | various | **Documented non-goal.** Adaptive fetch is not implemented; tests fail honestly (and no longer leak connections on teardown). |
| Long tail (72 classes, 459 tests) | various | Triage after the big clusters. |

Batch-cluster conversions landed 2026-07-22 (second wave):

- **BatchFailureTest** FAIL_VIA_SELECT_RUNTIME/LAST_ROW (8) -- a row-returning
  entry that fails mid-execute now surfaces the server error (window-atomic,
  all EXECUTE_FAILED) instead of a stale "returned a result set" outcome whose
  counts disagreed with the rolled-back window.
- **BatchExecuteTest.testSelectInBatch** (4) -- plain Statement batches now
  tolerate row-returning entries (rows discarded, count 0), matching pgjdbc;
  the prepared-statement batch path stays strict, as pgjdbc's does.
- **AutoSaveTransactionSettingsTest** (6) -- autosave=always no longer installs
  its savepoint before a transaction's first statement (pgjdbc #3307), so
  SET TRANSACTION ISOLATION LEVEL works.

Deliberate divergences, kept (these stay in the failed set):

- **BatchExecuteTest.testMultiStatementSqlInAddBatch** (4) -- pgjdbc rejects
  multi-statement SQL at addBatch (0A000); pg-java supports it via the
  sequential batch loop. A capability superset: kept.
- **BatchExecuteTest.testBatchWithRepeatedInsertStatement /
  testBatchWithTwoMultiInsertStatements** (4, insertRewrite=true) -- pgjdbc
  reports SUCCESS_NO_INFO (-2) for rewritten inserts; pg-java's rewrite
  reports exact per-element counts (CountSemantics.ONE_PER_ELEMENT,
  ADR-0014, documented as exact-and-spec-correct). More informative: kept.
- **BatchExecuteTest.testNoServerPrepareOneRow** (2) -- the compat
  PGStatement.isUseServerPrepare shim answers from the prepare threshold, not
  the statement's actual server-prepared state; a faithful answer needs the
  core to expose per-statement promotion state (tracked in
  docs/follow-up.md).
- **ArrayTest.testSetObjectFromJavaArray** (partial) -- pgjdbc rejects
  setObject with a generic Object[] (its array encoders key on the array's
  component type); pg-java infers the element type from the values and binds
  it successfully. A capability superset: kept (the test's failure-expected
  clauses fail honestly).
- **PreparedStatement64KBindsTest.executeWith65535BindsWorks** (18, the
  preferQueryMode=SIMPLE parameterizations) -- pgjdbc's SIMPLE mode inlines
  parameter values into the SQL text (parenthesizing numerics, E'...'-quoting
  strings against standard_conforming_strings, special-casing bytea/array/
  null). pg-java's SIMPLE mode instead refuses server-side parameters with a
  clear error ("use the EXTENDED or UNNAMED_ONLY query mode"). This is an
  intentional non-goal: literalizing untrusted values back into SQL text is
  the exact operation the extended protocol exists to avoid, and one missed
  edge (e.g. a negative numeric after a unary minus forming a `--` comment,
  a quote breaking out of a literal) is a query-corruption / injection
  hazard, not a failed test. The reward is thin -- SIMPLE mode is a niche
  (PgBouncer statement-mode / pre-3.0) corner, and every parameterized query
  works over the default extended protocol. Kept: use EXTENDED for parameters.
- **timestamptz/timetz JDBC type codes** -- pgjdbc reports Types.TIMESTAMP (93)
  and Types.TIME (92) for the with-timezone types; pg-java reports the JDBC
  4.2-correct TIMESTAMP_WITH_TIMEZONE (2014) / TIME_WITH_TIMEZONE (2013)
  everywhere (metadata and result sets). Correctness kept over legacy parity;
  fails DatabaseMetaDataTest.tables()/funcWithDirection()/
  funcReturningComposite() on their DATA_TYPE assertions.
- **NotifyTest (flaky, held out)** -- notifyArgument() and
  asyncNotifyWithEndlessTimeoutAndMessagesAvailableWhenStartingListening()
  each failed once in the 2026-07-22 runs and passed in every other: all
  NotifyTest methods LISTEN on the same channel name ('mynotification'), so
  under parallel method execution another test's NOTIFY can cross-deliver.
  Held out of the gated failed set (the gate flags a recurrence rather than
  silently expecting failure), like MiscTest.singleThreadCancel.
- **BatchDeadlockTest** (8) -- asserts on pgjdbc's internal wire-trace log
  lines ('FE=> Describe/Execute/Sync') captured from the java.util.logging
  'org.postgresql' logger. pg-java logs through slf4j with its own message
  format and does not emit pgjdbc's internal trace lines; matching them would
  mean reproducing pgjdbc's private logging format. Highly pgjdbc-specific:
  kept. (The deadlock-avoidance behavior itself -- windowed batch execution
  with bounded pipelining -- is covered by pg-java's own batch ITs.)

Long-tail conversions landed 2026-07-22 (verified by dedicated compat ITs /
unit tests; awaiting the next full-suite run for the baseline refresh):

- **UUIDArrayTest** `test1DWithSetObject`/`test2DWithSetObject` -- untyped
  `setObject` with a raw Java array now binds a PG array instead of the
  array's `toString()` (native jdbc `convert()` -> `PgArray.toList`).
- **BitFieldTest** (both) -- native `getObject` returns Boolean for a
  single-bit `bit`, and the compat ResultSet proxy wraps `bit(n>1)`/`varbit`
  text as `PGobject` (`BitFieldCompatIT`).
- **HStoreTest** (all 5) -- hstore's per-database OID is resolved lazily and
  an `HstoreCodec` registers on the core connection: `getObject` -> `Map`,
  metadata reports `hstore`/`java.util.Map`, and a `Map` parameter binds as
  typed hstore through the new core `TypedText` carrier (`HstoreCompatIT`,
  `org.postgresql.util.HStoreConverter`).

## Hang-class bugs found and fixed by this suite (regression-tested in core/jdbc)

- Login deadline was one-shot but the sslmode=prefer retry opened an unbounded
  second attempt (LoginTimeoutTest, 40-minute stall).
- `isValid(0)` cleared the standing network timeout instead of keeping the
  tighter bound (ConnectionValidTimeoutTest stall).
- Transaction boundaries (`setAutoCommit`/`commit`/`rollback`) threw
  "connection is busy" instead of closing an open streaming cursor, leaking
  connections and server-side locks (AdaptiveFetchSizeTest teardown deadlocked
  the suite until the task timeout).
