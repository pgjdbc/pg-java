# Architectural Decision Records

This directory records the architectural decisions for pg-java as individual,
numbered ADRs. Each ADR captures one decision: its context, the decision itself,
and the consequences. The implementation plan (`docs/plans/overall.md`) carries a
summary of each decision inline; these files are the canonical, citable record.

ADRs are append-only in spirit: once accepted, an ADR is superseded by a new one
rather than edited away. The "Status" line records its current state.

| ADR | Title |
| --- | --- |
| [ADR-0001](ADR-0001-io-and-concurrency-model.md) | I/O and concurrency model |
| [ADR-0002](ADR-0002-module-boundaries-and-dependency-policy.md) | Module boundaries and dependency policy |
| [ADR-0003](ADR-0003-testing-strategy.md) | Testing strategy |
| [ADR-0004](ADR-0004-compatibility-contract.md) | Compatibility contract (versions, protocol, defaults) |
| [ADR-0005](ADR-0005-pull-first-streaming-result-model.md) | Pull-first streaming result model |
| [ADR-0006](ADR-0006-public-native-api-design.md) | Public native API design |
| [ADR-0007](ADR-0007-exception-and-warning-model.md) | Exception and warning model |
| [ADR-0008](ADR-0008-buffer-and-memory-management.md) | Buffer and memory management |
| [ADR-0009](ADR-0009-tls-and-transport-security.md) | TLS and transport security |
| [ADR-0010](ADR-0010-secret-handling-boundary.md) | Secret-handling boundary |
| [ADR-0011](ADR-0011-type-system-strategy.md) | Type-system strategy |
| [ADR-0012](ADR-0012-prepared-statement-and-query-mode-policy.md) | Prepared statement and query-mode policy |
| [ADR-0013](ADR-0013-pooler-and-proxy-compatibility.md) | Pooler and proxy compatibility |
| [ADR-0014](ADR-0014-batch-array-rewrite.md) | Batch execution via array-parameter rewrite |
| [ADR-0015](ADR-0015-jdbc-url-scheme.md) | JDBC URL scheme ownership and driver arbitration |
| [ADR-0016](ADR-0016-batch-multi-values-rewrite.md) | Batch execution via multi-row VALUES rewrite |
| [ADR-0017](ADR-0017-json-value-type-and-binding.md) | JSON value type and binding |
| [ADR-0018](ADR-0018-composite-record-mapping.md) | Composite type mapping to Java records |
| [ADR-0019](ADR-0019-general-pipelining-api.md) | General pipelining API |
| [ADR-0020](ADR-0020-core-public-api-surface-and-stability.md) | Core public API surface and stability tiers |
| [ADR-0021](ADR-0021-single-sync-multi-values-batch-execution.md) | Single-Sync execution of the multi-row VALUES batch chunks |
| [ADR-0022](ADR-0022-package-root-and-coordinates.md) | Package root, module names, and Maven coordinates |
