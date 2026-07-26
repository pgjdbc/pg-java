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
| **A. Tests of pgjdbc internals** | 55 | 249 | No. Not measurable by any non-pgjdbc driver. |
| **B. Features we do not implement** | 21 | 133 | No, by decision -- each has an ADR or plan item. |
| **C. Behavior we do implement** | 26 | 192 | **Yes.** Real parity signal we are not measuring. |
| total | 102 | 574 | |

So of the 574 excluded test methods, **192 (33%) are a genuine blind spot** and
the other 382 are correctly out of scope. Bucket C is the number to quote when
someone asks what the exclusions hide. It is not counted in the 443 failures and
must not be presented as if it were passing.

### Burn-down progress (2026-07-26)

Every symbol on the "what unblocks the most" list below has now landed, plus the
three smaller ones each of those files also needed. **154 of the 192** are
unblocked at the compile level:

| symbol | methods | landed as |
| --- | --: | --- |
| `PGConnection.getAutosave()` | 25 | a getter over the connection's real mode |
| `org.postgresql.jdbc.PgArray` | 23 | decodes the literal through the core array codec |
| `PGResultSetMetaData` | 21 | base names over the row description, format from `ColumnMetadata` |
| `BaseConnection.isColumnSanitiserDisabled()` | 19 | constant false -- we always sanitise |
| `core.TypeInfo` | 18 | `JdbcTypes` for built-ins, `::regtype` for everything else |
| `PGProperty.SERVICE` / `CONNECT_EXECUTOR` / `ALLOW_ENCODING_CHANGES` | 17 | catalogued, all classified UNSUPPORTED |
| `util.DriverInfo` | 13 | version read from the driver, not a generated literal |
| `core.Field` | (with the above) | the two wire-format constants only |
| `org.postgresql.jdbc.PgStatement` | (with the above) | interface over `Statement` + `PGStatement` |

The last two carry no methods of their own in this table: `jdbc4/BinaryTest`
needed all three of `PGResultSetMetaData`, `core.Field` and `jdbc.PgStatement`
before it could compile, and its 6 are counted against `PGResultSetMetaData`.

Two of these needed a module seam rather than new behavior, since the knowledge
already existed one layer down and duplicating it would have meant two copies
that drift. Both use the friend-not-public shape from ADR-0020 section 2:
`org.postgresql.client.jdbc.internal` (the OID-to-`java.sql.Types` table and the
array materializer) is exported to the compat module, and core's existing
`org.postgresql.client.core.internal.jdbc` export widens to name it too, for an
array-literal decoder that has to reach a `ByteSlice` the compat layer may not
import directly.

**38 of the 192 remain**, in the five files whose blockers were never on the
short list: `jdbc2/TransactionStateTest` (16, `BaseConnection.getQueryExecutor()`
-- still the open decision), `util/ObjectFactoryTest` (9), `jdbc/PgSQLXMLTest`
(7), `jdbc/ScramTest` (7), `jdbc/DeepBatchedInsertStatementTest` (6), and the
handful of 1-to-3-method files.

Compile-level is the honest qualifier: these classes can now be *measured*, not
that they pass. The next suite run moves them out of the exclusion count and into
pass or fail, and some will fail -- `ColumnSanitiserDisabledTest` asserts the
behavior we deliberately do not implement, and `DatabaseMetaDataCacheTest`
asserts against pgjdbc's own internal query logging, for instance. That is the
trade this burn-down is making: a visible failure is worth more than an invisible
exclusion. Re-run the suite to replace these projections with measurements.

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

## C. Behavior we do implement (26 files, 192 methods) -- the real blind spot

Each of these tests something we support, and is excluded only because it
references one symbol our compat surface does not expose. They would produce
parity signal today if that symbol existed; whether they would *pass* is exactly
what we do not know.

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
| 7 | `jdbc/PgSQLXMLTest` | `org.postgresql.xml.*` factories |
| 7 | `jdbc/ScramTest` | `ScramAuthenticator.SCRAM_MAX_ITERATIONS` |
| 6 | `jdbc/DeepBatchedInsertStatementTest` | `core.ParameterList`, `core.Query` |
| 6 | `jdbc4/BinaryTest` | `PGResultSetMetaData`, `core.Field` |
| 6 | `jdbc4/DatabaseMetaDataHideUnprivilegedObjectsTest` | `haveMinimumServerVersion(ServerVersion)` |
| 3 | `jdbc2/SearchPathLookupTest` | `core.TypeInfo` |
| 3 | `jdbc2/DatabaseMetaDataCacheTest` | `core.TypeInfo` |
| 3 | `jdbc/LargeObjectManagerTest` | `PGConnection.getAutosave()` |
| 3 | `jdbc2/ConnectExecutorTest` | `PGProperty.CONNECT_EXECUTOR` |
| 2 | `jdbc2/optional/SimpleDataSourceWithSetURLTest` | `Driver.parseURL` |
| 2 | `jdbc2/ClientEncodingTest` | `PGProperty.ALLOW_ENCODING_CHANGES` |
| 1 | `jdbc2/optional/CaseOptimiserDataSourceTest` | `isColumnSanitiserDisabled()` |
| 1 | `jdbc2/TestACL` | `jdbc.PgDatabaseMetaData` |
| 1 | `jdbc2/CustomTypeWithBinaryTransferTest` | `core.QueryExecutor`, `util.PGBinaryObject` |
| 1 | `jdbc2/AutoRollbackTest` | `core.QueryExecutor`, `core.ResultHandler` |
| 1 | `jdbc2/LoginTimeoutInterruptTest` | `PGProperty.CONNECT_EXECUTOR` |

### What unblocks the most, per unit of work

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

`BaseConnection.getQueryExecutor()` (16 methods, `TransactionStateTest`) is the
awkward one: it hands out a pgjdbc internal, so satisfying it means either a
stand-in object or leaving that file excluded permanently. It tests
transaction-state tracking, which we do implement, so it is worth a decision
rather than silent exclusion.

Expect a mixed result if these land -- unblocking a class moves it into the
*measured* set, and some of it will land in the failure column. That is the
point: 192 unmeasured methods are worth more as failures we can see than as an
exclusion we cannot.
