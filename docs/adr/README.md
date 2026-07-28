# Architectural Decision Records

This directory records the architectural decisions for pg-java as individual,
numbered ADRs. Each ADR captures one decision: its context, the decision itself,
and the consequences. The implementation plan (`docs/plans/overall.md`) carries a
summary of each decision inline; these files are the canonical, citable record.

ADRs are append-only in spirit: once accepted, an ADR is superseded by a new one
rather than edited away. A decision that survives but whose details have moved on
gains an "Amendments" section instead; the "Status" line says so.

## Reading the status column

An accepted ADR is a decision, **not** a statement that the code does it yet. Two
of these describe designs nobody has built, and reading the index without that
caveat has misled people. So the table carries both:

- **Status** - the decision's own state (Accepted, Proposed, Superseded).
- **Built** - whether the code implements it. `yes` means it is in the shipped
  modules; a plan item (for example `N6.6`) means it is accepted but not yet
  written, and that item in `docs/plans/overall.md` tracks it.

Keep the `Built` column honest when landing work: an ADR that gains an
implementation should flip in the same series of commits.

| ADR | Title | Status | Built |
| --- | --- | --- | --- |
| [ADR-0001](ADR-0001-io-and-concurrency-model.md) | I/O and concurrency model | Accepted (amended) | yes |
| [ADR-0002](ADR-0002-module-boundaries-and-dependency-policy.md) | Module boundaries and dependency policy | Accepted | yes |
| [ADR-0003](ADR-0003-testing-strategy.md) | Testing strategy | Accepted | yes |
| [ADR-0004](ADR-0004-compatibility-contract.md) | Compatibility contract (versions, protocol, defaults) | Accepted (amended) | yes |
| [ADR-0005](ADR-0005-pull-first-streaming-result-model.md) | Pull-first streaming result model | Accepted (amended) | yes |
| [ADR-0006](ADR-0006-public-native-api-design.md) | Public native API design | Accepted | yes |
| [ADR-0007](ADR-0007-exception-and-warning-model.md) | Exception and warning model | Accepted | yes |
| [ADR-0008](ADR-0008-buffer-and-memory-management.md) | Buffer and memory management | Accepted | yes |
| [ADR-0009](ADR-0009-tls-and-transport-security.md) | TLS and transport security | Accepted | yes |
| [ADR-0010](ADR-0010-secret-handling-boundary.md) | Secret-handling boundary | Accepted | yes |
| [ADR-0011](ADR-0011-type-system-strategy.md) | Type-system strategy | Accepted | yes |
| [ADR-0012](ADR-0012-prepared-statement-and-query-mode-policy.md) | Prepared statement and query-mode policy | Accepted | yes |
| [ADR-0013](ADR-0013-pooler-and-proxy-compatibility.md) | Pooler and proxy compatibility | Accepted | yes |
| [ADR-0014](ADR-0014-batch-array-rewrite.md) | Batch execution via array-parameter rewrite | Accepted | yes |
| [ADR-0015](ADR-0015-jdbc-url-scheme.md) | JDBC URL scheme ownership and driver arbitration | Accepted | yes |
| [ADR-0016](ADR-0016-batch-multi-values-rewrite.md) | Batch execution via multi-row VALUES rewrite | Accepted | yes |
| [ADR-0017](ADR-0017-json-value-type-and-binding.md) | JSON value type and binding | Accepted | no (N6.6) |
| [ADR-0018](ADR-0018-composite-record-mapping.md) | Composite type mapping to Java records | Accepted | no (N6.3) |
| [ADR-0019](ADR-0019-general-pipelining-api.md) | General pipelining API | Accepted | yes |
| [ADR-0020](ADR-0020-core-public-api-surface-and-stability.md) | Core public API surface and stability tiers | Accepted | yes (see its Implementation status for the two corrections) |
| [ADR-0021](ADR-0021-single-sync-multi-values-batch-execution.md) | Single-Sync execution of the multi-row VALUES batch chunks | Accepted | yes |
| [ADR-0022](ADR-0022-package-root-and-coordinates.md) | Package root, module names, and Maven coordinates | Accepted | yes |
