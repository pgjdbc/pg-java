# ADR-0013: Pooler and proxy compatibility

Status: Accepted

## Context

Real deployments put PgBouncer (transaction pooling), RDS-Proxy-style systems, and
protocol-aware middleware between the driver and the server. These break
assumptions about server-side session state: named prepared statements, the
statement cache, `LISTEN/NOTIFY`, temp tables, advisory locks, `SET` state,
server-side cursors, protocol-version negotiation, and cancellation keys.

## Decision

Provide a pooler-compatible mode and document which features are unavailable under
transaction pooling, with CI coverage where feasible.

- Provide a pooler-compatible mode (e.g. unnamed-only or simple-query mode, disable
  the named-statement cache, avoid session-state assumptions) and document which
  features are unavailable under transaction pooling.
- Where feasible, CI exercises a PgBouncer transaction-pooling job.

## Consequences

- The driver works correctly behind transaction poolers when configured for it,
  instead of silently relying on session state that the pooler does not preserve.
- Feature availability under pooling is documented, not discovered in production.
- Pooled logical handles (`ConnectionPoolDataSource`) do not reset session state
  between handles. That is pgjdbc parity and a documented contract, not a gap to
  fix: an application that changes session state on a pooled handle must undo it.
- How rich the pooler-compatible mode should be (which features to actively police
  versus merely document) remains an open question to revisit.
