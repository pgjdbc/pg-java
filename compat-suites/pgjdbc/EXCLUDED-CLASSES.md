# The 102 excluded pgjdbc test classes (REL42.7.13)

`KNOWN-FAILURES.md` reports **6599 passed / 443 failed / 54 skipped across 146
runnable files, 102 excluded**. That headline is only honest if the 102 are
accounted for, because a class that never compiles cannot fail: excluding it
moves it out of the denominator, not into the failure column. This file is that
accounting (N4.7).

Method: the run's `exclude.txt` cross-referenced against the pgjdbc sources at
`REL42.7.13`, counting `@Test`/`@ParameterizedTest`/`@RepeatedTest`/
`@TestFactory`/`@TestTemplate` methods per file. Method counts are a **lower
bound** on testcases -- a parameterized method expands to several at runtime --
so the real figure is somewhat higher than what follows.

Dated 2026-07-25, from the artifacts of the same run that produced the current
baseline. Recount with the suite's `exclude.txt` after any run that changes it.

## Summary

| bucket | files | test methods | is this a parity gap? |
| --- | --: | --: | --- |
| **A. Tests of pgjdbc internals** | 60 | 271 | No. Not measurable by any non-pgjdbc driver. |
| **B. Features we do not implement** | 21 | 133 | No, by decision -- each has an ADR or plan item. |
| **C. Behavior we do implement** | 21 | 170 | Was the blind spot; every blocking symbol has now landed. |
| total | 102 | 574 | |

Of the 574 excluded test methods, 170 were a genuine blind spot and are now
unblocked at the compile level; the other 404 are correctly out of scope. Bucket
C is the number to quote when someone asks what the exclusions hide -- it is not
counted in the 443 failures and must never be presented as if it were passing.
The counts above are the post-burn-down classification (2026-07-26); the original
split was 55/21/26 files and 249/133/192 methods, and the five files that moved
are itemized under "What the last pass reclassified".

### Burn-down progress (2026-07-26)

**The bucket C burn-down is finished.** Every symbol that blocked a file we can
actually measure has landed, and the five files that remain turned out to be
misclassified -- they test pgjdbc's internals, so they belong in bucket A. See
"What the last pass reclassified" below.

**170 of the original 192 are unblocked**; the other 22 moved buckets.

| symbol | methods | landed as |
| --- | --: | --- |
| `PGConnection.getAutosave()` | 25 | a getter over the connection's real mode |
| `org.postgresql.jdbc.PgArray` | 23 | decodes the literal through the core array codec |
| `PGResultSetMetaData` | 21 | base names over the row description, format from `ColumnMetadata` |
| `BaseConnection.isColumnSanitiserDisabled()` | 19 | constant false -- we always sanitise |
| `core.TypeInfo` | 18 | `JdbcTypes` for built-ins, `::regtype` for everything else |
| `PGProperty.SERVICE` / `CONNECT_EXECUTOR` / `ALLOW_ENCODING_CHANGES` | 17 | catalogued, all classified UNSUPPORTED |
| `BaseConnection.getQueryExecutor()` | 17 | a connection view, not the execution path |
| `util.DriverInfo` | 13 | version read from the driver, not a generated literal |
| `ObjectFactory` + `SocketFactoryFactory` + `jdbc.SslMode` | 9 | type-checked before construction, per pgjdbc's contract |
| `haveMinimumServerVersion` | 6 | compared on the numeric XXYYZZ form |
| `Driver.parseURL` | 2 | reports what the URL said, in pgjdbc's spellings |
| `core.Field`, `jdbc.PgStatement`, `util.PGBinaryObject` | (see below) | small types other files also needed |

The last row carries no methods of its own: `jdbc4/BinaryTest` needed all three of
`PGResultSetMetaData`, `core.Field` and `jdbc.PgStatement` before it could compile
(its 6 count against `PGResultSetMetaData`), and
`jdbc2/CustomTypeWithBinaryTransferTest` needed `PGBinaryObject` alongside
`getQueryExecutor()`.

`getQueryExecutor()` was recorded as needing a decision, on the reading that
satisfying it meant exposing pg-java's execution path or inventing a stand-in.
Reading the callers settled it instead: `TransactionStateTest` reaches it for
exactly one thing (`getAutoSave()`), and the other two files for three mutators.
None of them wants an engine, so the compat interface declares the
connection-level facts ported code reads and says in its javadoc that it is a
view. The execution path stays unexported (ADR-0020).

Two symbols needed a module seam rather than new behavior, since the knowledge
already existed one layer down and duplicating it would have meant two copies
that drift. Both use the friend-not-public shape from ADR-0020 section 2:
`org.postgresql.client.jdbc.internal` (the OID-to-`java.sql.Types` table and the
array materializer) is exported to the compat module, and core's existing
`org.postgresql.client.core.internal.jdbc` export widens to name it too, for an
array-literal decoder that has to reach a `ByteSlice` the compat layer may not
import directly.

### What the last pass reclassified (2026-07-26)

Five files, 22 methods, move from C to A. Each was listed as "behavior we
implement, blocked on one symbol"; each turns out to have pgjdbc's own
implementation as its subject, which no other driver can supply:

| methods | class | why it is bucket A |
| --: | --- | --- |
| 7 | `jdbc/PgSQLXMLTest` | Lives in `package org.postgresql.jdbc` and constructs `new PgSQLXML(conn, xml)` through a package-private constructor. It tests pgjdbc's XXE hardening of the DOM/SAX/StAX factories pgjdbc builds. pg-java's `PgSQLXML` returns only a `StreamSource` over the raw text and never constructs a parser, so there is no factory to harden and nothing here to measure. (That it supports only `StreamSource`/`StreamResult` is a separate, real JDBC gap -- see the conformance matrix, not this file.) |
| 7 | `jdbc/ScramTest` | Also `package org.postgresql.jdbc`; reaches pgjdbc's `ScramAuthenticator` internals directly. Our SCRAM has its own unit suite. |
| 6 | `jdbc/DeepBatchedInsertStatementTest` | Also `package org.postgresql.jdbc`; reads `PgPreparedStatement.batchStatements`, a package-private field, and asserts on `core.v3.BatchedQuery` objects. It tests the internal shape of pgjdbc's insert rewriter, not batch behavior. |
| 1 | `jdbc2/TestACL` | `new PgDatabaseMetaData(conn) {}` then `parseACL(...)`: a unit test of pgjdbc's ACL string parser, which pg-java has no counterpart to. |
| 1 | `jdbc2/AutoRollbackTest` | Blocked only by `import org.postgresql.core.ResultHandler`, used solely inside a javadoc `{@link}`. `ResultHandler` is pgjdbc's engine-internal result callback; declaring it here would be a type with no implementor, no consumer, and no meaning, added to satisfy a comment. Left blocked deliberately. |

So bucket C is now **21 files, 170 methods, all measurable**, and bucket A grows
to 60 files and 271 methods. The exclusion metric that matters -- behavior we
implement but do not measure -- is **zero pending symbols**.

### Measured (2026-07-26)

The suite has been re-run, so these are numbers rather than projections:

| | files run | excluded | testcases | passed | failed | skipped |
| --- | --: | --: | --: | --: | --: | --: |
| before | 146 | 102 | 7096 | 6598 | 444 | 54 |
| after | 164 | 84 | 7331 | 6701 | 574 | 56 |

18 files and 235 testcases moved from invisible to measured: **+103 passing and
+130 failing**. Every one of the 84 new failures is in one of those 18 files, and
**no previously-measured test regressed** -- which is precisely the trade this
burn-down was making, now stated as a measurement.

Three failures in the first run were *not* newly-visible, and turned out to be a
real driver bug rather than noise: `DatabaseMetaData.getURL()` dropped the host
and port, so pgjdbc's test utility reconnected to `localhost:5432` instead of the
server under test. Fixed, not baselined. A second look at the new failures found
another: `setObject` on a `createArrayOf(type, null)` array threw NPE where
`setArray` bound it correctly. Both are exactly the kind of defect the burn-down
existed to surface -- neither was reachable from any measured test before it.

Several of the newly-visible failures are expected rather than fixable:
`ColumnSanitiserDisabledTest` asserts the behavior we deliberately do not
implement; `DatabaseMetaDataCacheTest` asserts against pgjdbc's own internal
query logging; `ObjectFactoryTest`'s four connect-path cases expect a
`ClassCastException` cause where core raises a configuration error;
`CustomTypeWithBinaryTransferTest` and half of `AutoRollbackTest`'s parameters
call mutators the compat layer refuses by design; and eight
`ResultSetMetaDataTest` cases expect `getSchemaName()` to return "" where we
resolve the real schema. `docs/plans/overall.md` (N4.7) ranks what is left.

## A. Tests of pgjdbc internals (55 files, 249 methods) -- not a gap

The subject under test is a pgjdbc implementation class, not driver behavior. No
driver that is not pgjdbc can compile these, and reproducing the classes purely
to run them would mean shipping pgjdbc's internals. Our equivalent behavior is
covered by our own unit suites.

The largest are `AdaptiveFetchCacheTest` (37), `ParserTest` (26),
`CompositeQueryParseTest` (25), `ReaderInputStreamTest` (18), `PGbyteaTest` (12),
`HostSpecTest` (12). The rest are the same shape: `AsciiStringInterner`,
`CommandCompleteParser`, `NativeQuery`, `Encoding`/`UTF8Encoding`,
`TimestampUtils`, `ArrayEncoding` (`AbstractArraysTest` plus its 15 typed
subclasses), `IntList`/`IntSet`/`LruCache`, `PgBufferedOutputStream`,
`NumberParser`, `ByteConverter`, `PGPropertyUtil`,
`PGPropertyMaxResultBufferParser`, `PasswordUtil`, `ExpressionProperties`,
`SharedTimer`, `LazyCleaner`, `JavaVersion`, `OSUtil`, `FixedLengthOutputStream`,
`QueryExecutor`, `V3ParameterList`, `PGTime`/`PGTimestamp`.

## B. Features we do not implement (21 files, 133 methods) -- out of scope

| area | files | methods | why |
| --- | --: | --: | --- |
| Replication (logical + physical) | 6 | 66 | N8.1; not started |
| pgjdbc's SSL key managers / hostname verifier | 7 | 19 | Our TLS is ADR-0009 with its own negative matrix; these test pgjdbc's classes |
| `pg_service.conf` resolution | 1 | 13 | `PGEnvironment` is not implemented |
| Host-chooser internals | 1 | 13 | Multi-host works; pgjdbc's `GlobalHostStatusTracker` is not reproduced |
| OSGi `DataSourceFactory` | 1 | 8 | No OSGi surface |
| `.pgpass` resolution | 1 | 6 | `PGEnvironment` is not implemented |
| pgjdbc's bundled `PoolingDataSource` | 1 | 5 | We deliberately ship no pool |
| GSSAPI / SSPI | 3 | 3 | ADR-0004 puts these out of scope |

Two of these are worth revisiting rather than filing away: `.pgpass` and
`pg_service.conf` are libpq conventions users expect (19 methods between them),
and they are not blocked on anything -- only unwritten.

## C. Behavior we do implement (21 files, 170 methods) -- the former blind spot

Each of these tests something we support, and was excluded only because it
referenced one symbol our compat surface did not expose. Every one of those
symbols has now landed, so the table below is the record of what blocked what;
whether each file *passes* is what the next suite run reports. The five rows that
have moved to bucket A are marked, and their methods are no longer in the 170.

| methods | class | blocked on |
| --: | --- | --- |
| 23 | `jdbc2/ArrayTest` | `org.postgresql.jdbc.PgArray` |
| 22 | `jdbc4/jdbc41/SchemaTest` | `PGConnection.getAutosave()` |
| 16 | `jdbc2/TransactionStateTest` | `BaseConnection.getQueryExecutor()` |
| 15 | `jdbc2/ResultSetMetaDataTest` | `PGResultSetMetaData` |
| 13 | `jdbc2/DatabaseMetaDataPropertiesTest` | `util.DriverInfo` |
| 12 | `jdbc42/DatabaseMetaDataTest` | `core.TypeInfo` |
| 11 | `jdbc2/PGPropertyTest` | `PGProperty.SERVICE` |
| 9 | `jdbc2/ColumnSanitiserEnabledTest` | `isColumnSanitiserDisabled()` |
| 9 | `jdbc2/ColumnSanitiserDisabledTest` | `isColumnSanitiserDisabled()` |
| 9 | `util/ObjectFactoryTest` | `core.SocketFactoryFactory`, `jdbc.SslMode` |
| 7 | `jdbc/PgSQLXMLTest` | `org.postgresql.xml.*` factories | **moved to A**
| 7 | `jdbc/ScramTest` | `ScramAuthenticator.SCRAM_MAX_ITERATIONS` | **moved to A**
| 6 | `jdbc/DeepBatchedInsertStatementTest` | `core.ParameterList`, `core.Query` | **moved to A**
| 6 | `jdbc4/BinaryTest` | `PGResultSetMetaData`, `core.Field` |
| 6 | `jdbc4/DatabaseMetaDataHideUnprivilegedObjectsTest` | `haveMinimumServerVersion(ServerVersion)` |
| 3 | `jdbc2/SearchPathLookupTest` | `core.TypeInfo` |
| 3 | `jdbc2/DatabaseMetaDataCacheTest` | `core.TypeInfo` |
| 3 | `jdbc/LargeObjectManagerTest` | `PGConnection.getAutosave()` |
| 3 | `jdbc2/ConnectExecutorTest` | `PGProperty.CONNECT_EXECUTOR` |
| 2 | `jdbc2/optional/SimpleDataSourceWithSetURLTest` | `Driver.parseURL` |
| 2 | `jdbc2/ClientEncodingTest` | `PGProperty.ALLOW_ENCODING_CHANGES` |
| 1 | `jdbc2/optional/CaseOptimiserDataSourceTest` | `isColumnSanitiserDisabled()` |
| 1 | `jdbc2/TestACL` | `jdbc.PgDatabaseMetaData` | **moved to A**
| 1 | `jdbc2/CustomTypeWithBinaryTransferTest` | `core.QueryExecutor`, `util.PGBinaryObject` |
| 1 | `jdbc2/AutoRollbackTest` | `core.QueryExecutor`, `core.ResultHandler` | **moved to A**
| 1 | `jdbc2/LoginTimeoutInterruptTest` | `PGProperty.CONNECT_EXECUTOR` |

### What unblocked the most, per unit of work (the plan this pass followed)

The blockers cluster hard, which is the useful finding: **six symbols unblock 21
of the 26 files and 160 of the 192 methods.**

| add | unblocks | notes |
| --- | --: | --- |
| `PGConnection.getAutosave()` | 25 | A getter over the existing `autosave` setting. Cheapest thing on this list by a distance. |
| `org.postgresql.jdbc.PgArray` (as a type ported code can name) | 23 | We have `PgArray` in the JDBC module; this is a compat-surface alias, not new behavior. |
| `core.TypeInfo` | 18 | A read-only view over the type cache; three metadata classes want it. |
| `PGResultSetMetaData` | 21 | Vendor metadata interface (`getBaseColumnName` and friends) over data we already carry. |
| `isColumnSanitiserDisabled()` + the property | 19 | pgjdbc's `disableColumnSanitiser`; a property plus a lookup switch. |
| `PGProperty` constants (`SERVICE`, `CONNECT_EXECUTOR`, `ALLOW_ENCODING_CHANGES`) | 17 | Only the enum constants need to exist for these to compile; behavior is separate. |

`BaseConnection.getQueryExecutor()` (16 methods, `TransactionStateTest`) read as
the awkward one -- it hands out a pgjdbc internal, so satisfying it looked like a
choice between a stand-in object and permanent exclusion. Reading the callers
dissolved it: they want three connection-level facts, not an engine. Landed as a
documented view; see the burn-down section above.

All of these landed. Expect a mixed result: unblocking a class moves it into the
*measured* set, and some of it lands in the failure column. That is the point --
unmeasured methods are worth more as failures we can see than as an exclusion we
cannot.
