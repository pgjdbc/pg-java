# ADR-0002: Module boundaries and dependency policy

Status: Accepted

## Context

The driver is a multi-module Maven project that will eventually carry a JDBC
layer, optional integrations, and a minimal-dependency core. Clear boundaries and
a dependency policy decided early prevent JDBC concerns and third-party types from
leaking into the protocol and core layers.

## Decision

Strict, one-directional layering with a minimal-dependency policy.

- `postgresql-client-protocol`: pure wire codecs and framing. No orchestration, no I/O, no
  JDBC, zero runtime dependencies.
- `postgresql-client`: transport, orchestration, authentication, type system,
  executor, public native API, connection lifecycle (no built-in pool). Runtime
  dependencies limited to SCRAM (ongres) and the SLF4J API.
- `postgresql-client-jdbc`: `java.sql.*` implemented on `postgresql-client`, including the SQL
  rewrite/parse layer.
- Optional side modules (not core): JSON adapters, OpenTelemetry/Micrometer
  metrics-and-tracing bindings.
- Logging via the SLF4J API only (no bundled binding). The protocol module stays
  log-free.
- `module-info.java` is added per module as its surface stabilizes (protocol
  after Phase 3, core before the JDBC module, jdbc in its own phase), not
  retrofitted at the end.

Dependencies flow strictly `postgresql-client-jdbc` -> `postgresql-client` -> `postgresql-client-protocol`.
No reverse or cyclic dependencies. JDBC types (`java.sql.*`) never leak below the
JDBC module.

## Consequences

- The protocol module is trivially reusable and fuzzable in isolation.
- Every new core dependency is a deliberate, license-vetted choice (see the C0.7
  dependency license gate); the maven-enforcer-plugin bans convergent/duplicate
  versions.
- JDBC ergonomics never dictate core API shape; the JDBC layer is a thin adapter.
- Optional integrations cannot pull weight into core.

## Amendments

- **Protocol types ride on core's public surface (pre-1.0, N7.3).** Core declares
  `requires transitive org.postgresql.client.protocol` and the codec SPI names
  `PgWriteBuffer` and `ByteSlice`, so a caller writing a codec compiles against
  protocol types. The layering rule above is unaffected -- nothing flows upward --
  but "protocol is an implementation detail of core" is not true of the exported
  API. Decide before the API freeze whether to bless that or unweld it.
