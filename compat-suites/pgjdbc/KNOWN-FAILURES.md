# Known failures against the pgjdbc suite (REL42.7.13 / PG16)

The committed baseline records the honest state of the compat driver against
pgjdbc's own suite: **7093 testcases -> 4195 passed, 2844 failed, 54 skipped**
across 145 runnable files (83 files have at least one failure). The gate fails
only on NEW failures, so every fix below shows up as a tracked improvement and
a baseline refresh locks it in.

History note: runs before 2026-07-09 reported zero failures because the test
JVM was silently running real pgjdbc's classes (the classpath swap did not
reach the Test task). The driver-identity guard now proves the swap statically
and from inside the test JVM on every run; only compile-side data from those
earlier runs (classification, exclusions, runnable-file counts) was valid.

## Failure clusters, ranked by size

| cluster (tests) | example | verdict |
| --- | --- | --- |
| RefCursorFetchTest (1536) | `fetchAllRows()` | **Fix next.** Refcursor support: `getObject()` on a `refcursor` column must yield a `ResultSet` (FETCH from the named portal); we return the cursor name as a String. One capability, half the failure count. |
| BatchFailureTest (160) + BatchExecuteTest (34) | `run()[...]` | **Fix candidate.** Batch semantics: per-statement update counts and `BatchUpdateException`/`EXECUTE_FAILED` arrays on partial failure differ from pgjdbc. |
| QuotationTest (144) | `bindInTheMiddle()` | **Investigate.** Quoting/escaping matrix; likely a lexer or parameter-splice difference. |
| DatabaseMetaDataTest (96) | various | **Mixed.** Metadata fidelity: expect a blend of quick fixes and documented divergences. |
| DateTest (96) | `testSetDate()` | **Investigate.** Date round-trips; binaryMode=FORCE cases now actually run, so binary date codec paths are newly exercised. |
| PreparedStatementTest (61), ResultSetTest (57) | various | **Mixed.** Core JDBC behavior diffs, triage one by one. |
| ArrayTest (46), PGObjectGet/SetTest (78) | various | **Fix candidates.** getObject/setObject type mappings for compat value types (PGmoney, geometric, arrays of them). |
| XADataSourceTest (33), ConnectionPoolTest (21) | various | **Investigate.** Pool/XA lifecycle semantics against the native delegates. |
| AdaptiveFetchSizeTest and friends | various | **Documented non-goal.** Adaptive fetch is not implemented; tests fail honestly (and no longer leak connections on teardown). |
| Long tail (66 classes, 382 tests) | various | Triage after the big clusters. |

## Hang-class bugs found and fixed by this suite (regression-tested in core/jdbc)

- Login deadline was one-shot but the sslmode=prefer retry opened an unbounded
  second attempt (LoginTimeoutTest, 40-minute stall).
- `isValid(0)` cleared the standing network timeout instead of keeping the
  tighter bound (ConnectionValidTimeoutTest stall).
- Transaction boundaries (`setAutoCommit`/`commit`/`rollback`) threw
  "connection is busy" instead of closing an open streaming cursor, leaking
  connections and server-side locks (AdaptiveFetchSizeTest teardown deadlocked
  the suite until the task timeout).
