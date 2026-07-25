# Charts

Mermaid diagrams of pg-java's structure and the flows through its more
involved internals. They render inline on GitHub and in most IDE markdown
previews. Each chart links back to the source files and ADRs it summarizes --
the diagrams are the map; the ADRs and code are the territory.

| Chart | What it shows |
| --- | --- |
| [01 -- Modules](01-modules.md) | Maven module dependency graph, what each layer adds between the application and the socket, and the main collaborators inside `postgresql-client`. Start here. |
| [02 -- Connection startup](02-connection-startup.md) | `PgConnections.connect`: multi-host failover, TLS negotiation (direct vs `SSLRequest`), the startup/authentication sequence (SCRAM with channel binding), and auth-method dispatch. |
| [03 -- Life of a query](03-life-of-a-query.md) | `executeQuery` from JDBC to the wire and back: simple vs extended protocol sequences, the query-mode/statement-cache decision tree, and the single read loop. Companion to the prose walkthrough in [docs/life-of-a-query.md](../life-of-a-query.md). |
| [04 -- Result streaming](04-result-streaming.md) | The `PgResultStream` hierarchy, the connection-busy lifecycle state machine, and the zero-copy transient-row model. |
| [05 -- Pipelining and batch](05-pipelining-and-batch.md) | The shared `PipelinedExchange` engine behind `PgPipeline` and `executeBatch`: window budgets, the pipelining deadlock and read-ahead, Sync sections, and error semantics. |

## Conventions

- Solid arrows are hard dependencies or the primary data/control flow; dotted
  arrows are auxiliary relationships (build-time, cache lookups, notes).
- Sequence diagrams show the *protocol messages* by their PostgreSQL names
  (`Parse`, `Bind`, `Sync`, `ReadyForQuery`, ...); the corresponding Java
  records live in `postgresql-client-protocol`.
- File references name the class (e.g. `WireChannel.java`) rather than pinning
  line numbers, since those drift.

## Updating

These are hand-maintained. If a chart contradicts the code, the code wins --
please fix the chart in the same commit where behavior changes.
