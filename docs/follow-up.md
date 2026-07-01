# Follow-ups deferred by the milestone loop

Items the permission-constrained local loop could not complete with a small, safe,
locally-verifiable change (no Docker, unit tests only). Each is deferred to the noted
milestone -- mostly N3.6 (integration tests against a live PostgreSQL), where the
server-observable behaviour can actually be verified.

## N3.4 -- JDBC type cluster (remaining parts)

Done already: type propagation on `setNull`/`setObject(targetSqlType)` (core `TypedNull`),
and `RETURNING` for a data-modifying `WITH` (N3.7). The rest is deferred:

- **Multiple result sets** (`getMoreResults`/`getResultSet` across a multi-statement
  execution). Requires a core change to the pull-stream contract: `PullResultStream`
  currently drains to `ReadyForQuery` and auto-releases the connection on the first
  result's terminal `CommandComplete` (ADR-0005). Surfacing later results needs an
  opt-in `nextResult()` that defers release until `ReadyForQuery`, plus JDBC wiring in
  `PgStatement.getMoreResults`/`consume`. Core `nextResult()` is MockServer-verifiable,
  but the contract change is higher-risk and was left out of the unsupervised loop.
  Files: `pg-java-core/.../PullResultStream.java`, `SimpleQueryResultStream.java`,
  `PgResultStream.java`; `pg-java-jdbc/.../PgStatement.java` (`getMoreResults` :306,
  `consume` :127).
- **CALL procedures + INOUT** (`escapeSyntaxCallMode=call`). `PgCallableStatement.execute`
  always rewrites `{call f(...)}` to `SELECT * FROM f(...)` and skips OUT indices when
  binding. Needs an `escapeSyntaxCallMode` connection property (config plumbing) and, for
  `call` mode, a `CALL f($1,$2)` rewrite that binds all parameters (OUT as placeholder,
  INOUT as input) and maps OUT/INOUT results in parameter order. The SQL-rewrite string is
  unit-testable, but real INOUT round-trips need a live PG11+ procedure -> N3.6.
  Files: `pg-java-jdbc/.../PgCallableStatement.java`, `SqlParser.java`, `PgConnection.java`,
  `pg-java-core/.../PgConnectionConfig.java`, `ConnectionStringParser.java`.
- **Generated-keys by column index.** `PgStatement.execute/executeUpdate/executeLargeUpdate
  (sql, int[])` currently fall back to `RETURNING *` and return all columns. A faithful
  narrowing must project the buffered key result down to the requested 1-based ordinals
  (JDBC ordinals cannot be mapped to `RETURNING` columns without a catalog lookup, so this
  is a documented approximation, as in pgjdbc). Needs a projected `RowMetadata` + row
  slice; marginal value, deferred. Files: `pg-java-jdbc/.../PgStatement.java`
  (`bufferKeys` :156, `getGeneratedKeys` :227, the `int[]` overloads :181-218).

## N3.6 -- JDBC integration suite (expansion)

The harness and an initial suite landed (`AbstractJdbcPostgresIT` + `DriverConnectIT`,
`ResultSetQueryIT`, `GeneratedKeysIT`). Remaining ITs to broaden coverage:

- **PgBouncer-JDBC pass** -- mirror the core `AbstractPgBouncerIT` (private Docker network +
  `edoburu/pgbouncer` in transaction-pooling mode) for a `java.sql.Connection`, and assert a
  simple CRUD + transaction works through the pooler.
- **Scrollable/updatable ResultSet IT** -- `TYPE_SCROLL_INSENSITIVE`/`CONCUR_UPDATABLE`
  navigation and `updateRow`/`insertRow`/`deleteRow` over live rows.
- **DatabaseMetaData IT** -- `getTables`/`getColumns`/`getPrimaryKeys`/`getTypeInfo` against
  real catalogs (validates N3.3, which is unit-tested only).
- The server-executing conformance assertions from N3.5, and the N3.4 items (CALL/INOUT,
  multiple result sets) once their code lands.
