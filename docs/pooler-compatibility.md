# Pooler and proxy compatibility

This note documents how pg-java behaves behind connection poolers and protocol-aware
middleware, and which features are unavailable under transaction pooling (ADR-0013).
Current as of 2026-07-28; the PgBouncer integration harness (`AbstractPgBouncerIT`)
pins the behavior described here.

## Pooler-compatible mode

`PgConnectionConfig.builder().poolerCompatible()` configures a connection for
transaction-pooling middleware (PgBouncer in `transaction` mode, RDS-Proxy-style systems):

- **Query mode `unnamed-only`** - parameterized queries use the extended protocol's unnamed
  statement and portal, so no named statement is ever created on the server.
- **Named-statement cache disabled** (`prepareThreshold=0`, `preparedStatementCacheQueries=0`)
  - no `prepareThreshold` promotion, so no server-side statement state accumulates and is
  later referenced across a pooled transaction boundary.

Equivalently, set `preferQueryMode=unnamed-only&prepareThreshold=0&preparedStatementCacheQueries=0`
in the connection string.

## Unavailable under transaction pooling

These rely on session or cross-transaction state that a transaction pooler does not preserve
(each transaction may land on a different server session):

- **Named/server-prepared statements** and the statement cache (hence pooler-compatible mode
  disables them).
- **LISTEN / NOTIFY** - notifications are delivered to a specific backend session.
- **Session GUCs** set with `SET` (not `SET LOCAL`) and expected to persist across statements.
- **Advisory locks** held across statements, and session-lifetime temp tables.
- **`WITH HOLD` / server-side cursors** that outlive a transaction; the driver's fetch-size
  portal resumption requires the transaction to stay open on the same session.
- **Backend cancellation keys** may target a backend the pooler no longer routes to.

## Notes

- Statement-level pooling (PgBouncer `statement` mode) additionally forbids multi-statement
  transactions; use autocommit.
- Session pooling preserves session state and imposes none of the above restrictions.
- CI exercises PgBouncer transaction pooling: `AbstractPgBouncerIT` starts its own
  `edoburu/pgbouncer` container on a private Docker network, so every integration
  matrix leg runs the pooled tests. (It is skipped when `pg.it.host` points the
  suite at an external server, since that mode provisions no containers.)
