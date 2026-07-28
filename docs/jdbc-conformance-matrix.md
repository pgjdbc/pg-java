# pg-java JDBC conformance / triage matrix (C23.15 / N3.5)

A feature-by-feature classification of the `postgresql-client-jdbc` layer against the JDBC 4.x
contract, grounded in the code (as of 2026-07-28). Code citations use `File.method` form
rather than line numbers, which rot. It is the C23.15 deliverable: it tells a migrating user
exactly what is supported, limited, deliberately unsupported, deferred, or not applicable
to PostgreSQL.

The SQL-executing half of a conformance suite (assertions that run statements against a
live server and inspect results/metadata) is covered by the JDBC integration tests under
**N3.6**; this document plus `JdbcConformanceMatrixTest` pin the classification itself so it
cannot silently drift. Deliberately-unsupported methods throw
`SQLFeatureNotSupportedException` (never a silent no-op), so the unsupported set is
greppable in the source. One documented exception: the `PooledConnection`
statement-event listener registrations are deliberate no-ops (see the Driver,
DataSource table) because pooling frameworks register listeners unconditionally and
throwing would break them.

## Legend

- **FULL** -- supported and unit- and/or integration-tested.
- **LIMITED** -- supported with a documented limitation.
- **UNSUPPORTED** -- deliberately unsupported; throws `SQLFeatureNotSupportedException`.
- **DEFERRED** -- planned; not yet implemented (milestone noted).
- **N/A** -- not applicable to PostgreSQL / this driver's design.

## Driver, DataSource

| Feature | Status | Notes |
| --- | --- | --- |
| `Driver` connect / `acceptsURL` / `getPropertyInfo` | FULL | `PgDriver` (C23.3); `authenticationPluginClassName` supported (N4.5) |
| `DataSource` (plain) | FULL | `PgSimpleDataSource` (C23.5) |
| `ConnectionPoolDataSource` | FULL | `PgConnectionPoolDataSource` / `PgPooledConnection` |
| `XADataSource` / 2PC | FULL | `PgXADataSource` / `PgXAResource` over `PREPARE TRANSACTION` |
| `getParentLogger()` | UNSUPPORTED | logging is SLF4J, not JUL (`PgDriver.getParentLogger`, `PgSimpleDataSource.getParentLogger`) |
| `PooledConnection.add/removeStatementEventListener` | UNSUPPORTED | statement pooling is unimplemented, so statement events are never fired; the register/unregister calls are deliberate NO-OPS rather than throws, because pooling frameworks register listeners unconditionally (`PgPooledConnection.addStatementEventListener`; N1.20, pinned by `JdbcConformanceMatrixTest`) |

## Connection

| Feature | Status | Notes |
| --- | --- | --- |
| autocommit, isolation, read-only, `isValid`, warnings, `unwrap` | FULL | C23.4 |
| holdability (both `HOLD_CURSORS_OVER_COMMIT` / `CLOSE_CURSORS_AT_COMMIT`) | FULL | validated in `PgConnection` |
| savepoints | FULL | C23.11 |
| `nativeSQL` / escape processing | FULL | `SqlParser` (`{fn ...}`, `{call ...}`, date/time literals, outer joins) |
| `createArrayOf` | LIMITED | builds a bindable `JdbcArray` (`PgConnection.createArrayOf`); built-in element type names map to OIDs, an unrecognized name falls back to server inference (`JdbcTypes.oidForName`) |
| custom type maps (`get/setTypeMap`) | UNSUPPORTED | `PgConnection.setTypeMap` |
| `setNetworkTimeout` enforcement | FULL | applied to the socket read timeout via core (`PgConnection.setNetworkTimeout`); survives `isValid` / the NOTIFY listener (A7-F6) |

## Statement / PreparedStatement

| Feature | Status | Notes |
| --- | --- | --- |
| execute / update / large-update, fetch size, max rows, escape processing | FULL | C23.6 |
| `PreparedStatement` + `ParameterMetaData` | FULL | C23.8 |
| generated keys (`RETURNING` rewrite; by column name) | FULL | C23.11 + N3.7 |
| generated keys by column *index* | FULL | `RETURNING *` narrowed to the requested table ordinals (N3.10); an out-of-range ordinal is rejected. pgjdbc declines the feature with `0A000` |
| `setNull` / `setObject(targetSqlType)` typing | FULL | type propagated via core `TypedNull` (N3.4) |
| binary parameter binding | LIMITED | parameters sent as text; result columns can be binary (N3.2) |
| `setArray` | FULL | binds a `PgArray` / `Object[]` via the element-OID array codec; a primitive-base array throws `SQLFeatureNotSupportedException` (`PgPreparedStatement.setArray`) |
| `setRef` | UNSUPPORTED | `PgPreparedStatement.setRef` |
| `setRowId` | N/A | PostgreSQL has no ROWID (`PgPreparedStatement.setRowId`) |
| `setSQLXML` / stream setters | LIMITED | supported; large values bounded (> 2GB rejected, N3.7) |
| `setQueryTimeout` / `setMaxFieldSize` enforcement | FULL | query timeout applied to core before execute (`PgStatement.applyQueryTimeout`); max field size truncates `String` / `byte[]` columns (`PgResultSet.truncatesAt`) |
| multiple result sets (`getMoreResults`) | YES | a multi-statement `execute` buffers every result up front, so the connection is idle when it returns; the streaming path (`fetchSize > 0`, forward-only, autocommit off) surfaces the first, as pgjdbc's cursor mode does |
| named cursors (`setCursorName`) | UNSUPPORTED | `PgStatement.setCursorName` |
| batch execution | FULL (pipelined) | C23.13; prepared batches pipeline via N5.2, plain statement batches via `PgPipeline` in 128-entry window-atomic sections (ADR-0019); multi-statement entries fall back to the per-entry loop |

## CallableStatement

| Feature | Status | Notes |
| --- | --- | --- |
| `{call fn(...)}` as `SELECT * FROM fn(...)`, positional OUT via result columns | FULL | C23.16 |
| `CALL` procedures (`escapeSyntaxCallMode`) + INOUT | FULL | `select` (default), `callIfNoReturn`, `call` (N3.9); under CALL every parameter is an argument, an OUT-only one as NULL |
| name-bound parameters | UNSUPPORTED | positional only (`PgCallableStatement`) |

## ResultSet

| Feature | Status | Notes |
| --- | --- | --- |
| forward-only, `getXxx`, `wasNull`, conversions | FULL | C23.7 |
| numeric getter overflow detection | FULL | `getByte`/`getShort` reject out-of-range (N3.7) |
| binary column decoding | FULL | stable scalars decode binary (N3.2) |
| single-value streams (`getBinaryStream`/`getCharacterStream`) | FULL | C23.7 |
| `TYPE_SCROLL_INSENSITIVE` (scrollable) | FULL | `MaterializedResultStream` |
| `CONCUR_UPDATABLE` | LIMITED | requires a primary key; else `SQLFeatureNotSupportedException` (`PgResultSet.ensureUpdatable`) |
| forward-only scroll ops (`isLast`, `absolute`, non-`FETCH_FORWARD`) | UNSUPPORTED | `PgResultSet.isLast` / `absolute` / `setFetchDirection` |
| `refreshRow` / named cursor | UNSUPPORTED | `PgResultSet.refreshRow` |
| `TYPE_SCROLL_SENSITIVE` | N/A | PostgreSQL has no sensitive cursors; downgraded to insensitive |

## Types (read side)

| Feature | Status | Notes |
| --- | --- | --- |
| scalars, temporal, uuid, json/jsonb, network types | FULL | Phase 10 |
| `Array` (read) | FULL | `JdbcArray`; `getResultSet` returns a scrollable (index, value) view, with nested elements as arrays. Elements follow JDBC Appendix B, so a `timestamp[]` yields `Timestamp[]`. `getBaseType` for `timestamptz` is `TIMESTAMP_WITH_TIMEZONE` (JDBC 4.2), where pgjdbc reports `TIMESTAMP` |
| `Blob` / `Clob` / `SQLXML` / `Struct` (read) | FULL | C23.16 |
| arrays / ranges / interval as *parameters* | FULL | element-OID-keyed codec resolution (N3.1) |

## DatabaseMetaData

| Feature | Status | Notes |
| --- | --- | --- |
| identifiers, capabilities, type info | FULL | C23.12 |
| catalog queries (tables/columns/keys/indexes/procedures/functions/UDTs) | FULL | real `pg_catalog` queries (N3.3) |
| secondary catalog methods (procedure/function columns, privileges, best row identifier, version columns, attributes) | FULL | real `pg_catalog` queries (N3.3, N3.11) |
| `getSuperTypes` / `getSuperTables` | N/A | SQL:1999 typed-table inheritance, which PostgreSQL does not have; shaped-empty rather than pgjdbc's `SQLFeatureNotSupported` |
| `getPseudoColumns` | N/A | PostgreSQL's system columns are not row-identifier columns omitted from `getColumns`; shaped-empty, as above |
| `getDriverName()` pgjdbc-shaped | FULL | pgjdbc-identical `PostgreSQL JDBC Driver` for dialect autodetection parity (`PgDatabaseMetaData.getDriverName`, N4.2) |

## Notes on verification

- **Locally pinned** (`JdbcConformanceMatrixTest`, no server): the connection-free
  UNSUPPORTED methods -- `PgDriver.getParentLogger`,
  `PgSimpleDataSource.getParentLogger`, and `JdbcArray.getResultSet` on an array built
  without a result-set builder (the compat layer's shape) -- plus the connection-free
  FULL/LIMITED classifications that were reclassified out of DEFERRED: `getDriverName()`
  (FULL, pgjdbc-identical) and `createArrayOf` element-name resolution (LIMITED: built-in
  and ANSI names, with or without a declared length, map to an OID; unknown names fall
  back to server inference), so a row cannot silently drift back.
- **Under N3.6** (live server): SQL-executing conformance assertions -- CallableStatement
  round-trips, scrollable/updatable result sets over real rows, `Blob`/`Clob`/`SQLXML`
  read-back, generated keys end-to-end, and the binary result-format wire-compat edge
  values (N3.2).
