# ADR-0004: Compatibility contract (versions, protocol, defaults)

Status: Accepted (amended 2026-07-25; see Amendments)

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

## Amendments

- **Supported servers is 9.1-18, not 14-18 (2026-07-25).** The decision above
  says "maintained majors 18/17/16/15/14", which was true when written and has
  been overtaken. Version-dependent behavior is capability-gated down to
  PostgreSQL 9.1 (`docs/plans/overall.md`), and CI's push matrix runs the full
  9.1-18 range; pull requests run 14-18 for fast feedback. AGENTS.md points here
  as the definition of the supported range, so the definition is restated:

  - **Maintained floor, gated on every PR:** 14, 15, 16, 17, 18.
  - **Supported and swept on pushes to main:** 9.1 through 18. A test that needs
    a newer server skips itself via `assumeServerAtLeast` rather than failing.
  - Extending below 9.1 needs a non-official image (Docker Hub's `postgres`
    images stop at 9.x), which is why the floor sits there rather than at 8.4.

- **CI now exercises protocol 3.2; it previously did not (2026-07-25).** The
  decision above claims "CI exercises both the 3.0-default and the 3.2-latest
  paths". That was aspirational: no integration test set `protocolVersion`, so
  the 3.2 request and the `NegotiateProtocolVersion` downgrade had only ever
  been answered by `MockServer` - a mock whose reply and expectation are written
  by the same hand. Now:

  - `pg.it.protocolVersion` re-runs the whole core IT suite under a chosen
    policy, and a CI leg runs it on PG18 with `latest`.
  - `ProtocolVersionNegotiationIT` pins both directions on whatever server the
    leg supplies: 3.2 accepted on PG18+, downgrade to 3.0 on everything older,
    with a usable session and a decodable cancellation key either way.
