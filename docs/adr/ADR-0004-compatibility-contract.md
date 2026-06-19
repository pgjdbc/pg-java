# ADR-0004: Compatibility contract (versions, protocol, defaults)

Status: Accepted

## Context

The driver must state which servers and protocol versions it supports and how it
negotiates them. PostgreSQL 18 introduced protocol 3.2 (including variable-length
cancellation keys); protocol 3.1 was effectively skipped because some middleware
(notably a PgBouncer negotiation bug) rejects an unsupported minor version rather
than negotiating downward. libpq still defaults to 3.0.

## Decision

Explicit supported-version set, a conservative default protocol with opt-in
upgrade, and capability gating derived from the server.

- Supported servers: maintained majors 18/17/16/15/14; optional dev/beta.
- Protocol version policy, default 3.0:
  - `protocolVersion=3.0` is the default, for maximum compatibility with old
    servers and protocol-aware middleware.
  - `protocolVersion=latest` opts into requesting 3.2 and handling
    `NegotiateProtocolVersion` fallback.
  - `protocolVersion=3.2` is available for direct PG18+ deployments.
  - The decoder always supports variable-length `BackendKeyData` (3.2/PG18 made
    the secret 4..256 bytes; 3.0 always used 4 bytes).
  - Cancellation sends the key form appropriate to the negotiated protocol (see
    ADR-0001 / C14.1); unknown/middleware keys are preserved as raw bytes, never
    reinterpreted.
  - CI exercises both the 3.0-default and the 3.2-latest paths.
- Compatibility levels are explicit choices, not accidents: where libpq and
  pgjdbc differ (notably the meaning of `ssl=true`, ADR-0009), we pick the safer
  behavior and document the divergence.
- Capability gating: version-dependent features (SCRAM PG10+, multirange and
  numeric `Infinity` PG14+, `MERGE` tag PG15+, `sslnegotiation=direct` PG17+,
  protocol 3.2 PG18+) check a capability set derived from `server_version` and
  `ParameterStatus`. Built-in type OIDs are global; user-defined type OIDs are
  per-database and never cached globally.
- Out-of-scope auth: GSSAPI/Kerberos, SSPI, and OAUTHBEARER. The protocol still
  decodes their request messages so an unsupported mechanism fails with a clear
  "unsupported authentication mechanism" error, not a protocol violation.

## Consequences

- Out of the box the driver connects to old servers and proxies; high-performance
  3.2 features are an explicit opt-in.
- A single capability model gates feature availability instead of scattered
  version checks.
- Unsupported auth mechanisms fail with a clear message rather than a confusing
  protocol error.
