# ADR-0006: Public native API design

Status: Accepted

## Context

The native API is the product; the JDBC layer is an adapter on top. Designing the
public surface deliberately, before the executor hardens, keeps it coherent and
lets known JDBC needs inform its shape without letting JDBC dictate it.

## Decision

Design the surface as a deliberate unit, as interfaces first, informed by but not
mirroring JDBC.

- Define the connection/client type, configuration entry point and builder, the
  pull `PgResultStream`/`Row`, result summary, and the exception tree as
  interfaces with no implementation first.
- Let known JDBC needs (pull semantics, per-row lifetime, generated keys, param
  typing) inform these shapes now, so the JDBC layer is a thin adapter later.
- Names read naturally for PostgreSQL users and do not mirror JDBC. Blocking
  signatures; no async anticipation (ADR-0001).
- API-review checkpoints after the simple path (Phase 9) and after the extended
  path (Phase 11).

## Consequences

- The core API stays idiomatic for PostgreSQL users rather than JDBC-shaped.
- Interface-first design allows the executor to evolve behind a stable surface.
- Two scheduled API reviews catch shape problems before they ossify.
