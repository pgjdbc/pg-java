# Integration-test suite: continuation handoff

We are building out the integration-test suite for pg-java, a from-scratch PostgreSQL
driver for the JVM. Maven multi-module: postgresql-client-protocol, postgresql-client, postgresql-client-jdbc,
postgresql-client-pgjdbc-compat. All integration tests so far live in
`postgresql-client/src/test/java/org/postgresql/client/core/it/`.

## State

- ~67 integration-test (`*IT`) classes exist and are committed; the working tree should be
  clean.
- Coverage is broad and deep: connectivity/TLS/MD5 auth, COPY (text/csv/binary/extended),
  every data-type family (ints, char, numeric/float, bool/bytea, ranges, temporal, arrays,
  uuid/json/network/xml/bit, geometric), json ops, transactions, savepoints, statement
  caching + lifecycle, user-defined types, errors/constraints/SQLSTATE, notices,
  LISTEN/NOTIFY, cursors/fetch, cancellation/timeout, result summary, query modes,
  connection lifecycle + resilience (backend termination) + pool reuse, runtime params +
  live ParameterStatus, large values/TOAST, RETURNING, parameter binding, connection
  strings, busy contract, advisory locks, catalog introspection, upserts, CTEs, generated
  columns, enum params, VALUES/set-ops, string/math/date-time functions, casting, sequences,
  null/conditional, and 10 column-metadata classes; plus channel-binding modes and direct
  TLS (sslnegotiation=direct).

## How we work (follow exactly)

- Fan out 5 sub-agents in parallel per round, each writing ONE new `*IT` class. Agents are
  WRITE-ONLY: they read source for API accuracy, write the file, verify pure ASCII with
  `grep -nP '[^\x00-\x7F]' <file>`, and do NOT run maven.
- Before briefing agents, read the relevant main-source APIs yourself so the briefs are
  exact (the agents cannot compile-check).
- After agents finish: run
  `mvn -q -pl postgresql-client spotless:apply -DspotlessFiles='...'` on the new files, then
  `git add` + commit EACH class separately with a descriptive message. ALWAYS run
  spotless:apply before committing (spotless-check gates the verify phase).
- Verification is deferred and run en-masse by the user via
  `mvn clean compile test verify -Pintegration-tests`. When the user pastes a failure, fix
  it (almost always a wrong test premise), spotless, commit.
- Tests run under Testcontainers (postgres:17); the suite is parameterized by the
  `pg.it.image` system property. TLS tests extend `AbstractTlsPostgresIT`; plain tests
  extend `AbstractPostgresIT` (provides `connectionConfig()` + a shared container).

## Project conventions / gotchas

- ASCII-only source everywhere: no em-dashes, no raw non-ASCII. Build multibyte test data
  from code points (`StringBuilder.appendCodePoint`), never literal unicode; the Edit/Write
  tools transcode literal escapes to UTF-8, so write such data via code points and verify
  with the grep.
- No AI attribution in commit messages.
- Run `mvn spotless:apply` before every commit.
- Execution-time errors raised AFTER RowDescription (e.g. `SELECT value::domain`, per-row
  cast failures, cancellation/statement_timeout) surface from `PgResultStream.next()`, NOT
  from `execute()`/`close()` (close drains silently). When a SELECT is expected to fail,
  CONSUME the stream (`try (rs) { while (rs.next()) {} }`) inside the `assertThrows` lambda.
- `getBytes()` returns the raw column text; use `get(i, byte[].class)` to decode bytea.
- Domain columns report their BASE type OID in result metadata (int4 = 23), not the domain
  OID; a domain NOT NULL violation is SQLSTATE 23502 (PgIntegrityConstraintException).
- Known driver gaps (do not test around them; they are real limitations to confirm/file):
  interval/range/array PARAMETER binding is unsupported; binary result format is largely
  unimplemented (`SimpleRow` always decodes `FORMAT_TEXT`).

## What to do next (breadth is saturated; pivot to high impact)

1. PgBouncer transaction-pooling compatibility (ADR-0013, `docs/pooler-compatibility.md`,
   `poolerCompatible()`): run the driver through a real PgBouncer container in transaction
   mode. Verify `poolerCompatible()` works and that session-scoped features (named prepared
   statements, LISTEN/NOTIFY, session GUCs, advisory/WITH HOLD cursors) degrade or fail as
   documented. Needs a PgBouncer Testcontainer; confirm that is in scope first.
2. PG version matrix: run the existing suite against PG 14/15/16/17/18 via `pg.it.image`
   (CI config or a local sweep). Near-zero new code, big coverage multiplier.
3. (Lower) Mutual TLS (client certs) extending `AbstractTlsPostgresIT`; deeper failure modes.

Start by confirming which of (1)/(2) to pursue and whether adding a PgBouncer container / CI
matrix is acceptable, then proceed with the 5-agent write-only workflow above.
