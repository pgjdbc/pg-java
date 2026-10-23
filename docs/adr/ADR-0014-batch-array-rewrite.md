# ADR-0014: Batch execution via array-parameter rewrite

Status: Accepted

## Context

A JDBC batch (`addBatch`/`executeBatch`) of a single parameterized statement runs
today as N separate executions: for each batch element the driver sends
Bind/Execute/Sync and waits for the reply before the next. Over a link with
round-trip latency L that is N*L -- the classic latency wall for bulk DML, and
the case pgjdbc's `reWriteBatchedInserts` exists to address. The dominant batch
workload in practice is bulk INSERT.

An INSERT batch can instead be collapsed into a single statement whose parameters
are PostgreSQL arrays:

```sql
-- user SQL, batched N times:
INSERT INTO t (a, b, c) VALUES (?, ?, ?)
-- rewritten (one execution, three array parameters of length N):
INSERT INTO t (a, b, c) SELECT * FROM unnest(?::int4[], ?::text[], ?::timestamptz[])
```

This is strictly better than pgjdbc's multi-row `VALUES (?,?),(?,?),...` rewrite:
the SQL text is **constant** regardless of batch size (one prepared statement,
planned once, perfect cache reuse), it uses only M parameters (one array per
column) so it never approaches the 65535-parameter protocol cap and needs no
chunking, and it is a single round-trip and a single server-side execution. The
same shape generalizes to `DELETE ... WHERE id = ANY(?::int8[])` and to UPDATE via
an array join.

But rewriting changes observable semantics, and the safety of doing so differs by
statement kind:

- **INSERT** -- each `VALUES` row inserts exactly one row, so per-element update
  counts are all 1; the rewrite is semantically transparent for counts. Safe.
- **DELETE/UPDATE** -- only the aggregate affected-row total is knowable from a
  single execution; per-element counts cannot be reconstructed. Code that relies
  on per-element counts (optimistic-locking `rowCount == 1` checks, JPA/Hibernate)
  breaks silently. UPDATE has a sharper hazard: when two batch entries target the
  same row, `UPDATE ... FROM unnest(...)` applies one arbitrarily-chosen source row
  rather than the sequential last-wins outcome, so the **final state can differ**,
  not just the counts. Statement-level triggers also fire once rather than N times.

Because the transform is dialect-sensitive SQL parsing, must be opt-in, and must
be stable across driver upgrades, it should be a pluggable, versioned boundary
rather than logic baked into the executor.

## Decision

Add an opt-in, pluggable, versioned transform that rewrites a batched parameterized
statement into one array-parameterized statement, selected by a connection property.

### The SPI (in `postgresql-client-jdbc`)

`BatchArrayRewriter.rewrite(String sql, int parameterCount)` returns an
`Optional<RewriteResult>`; empty declines and the driver runs the batch normally.
`RewriteResult` carries:

- `sql` -- the rewritten statement, whose parameters are all arrays;
- `arrayParameterSources` -- for each array parameter (in the rewritten statement's
  parameter order), the index of the original per-row `?` whose values across all
  batch rows form that array's elements. This is how the driver transposes N rows
  of M scalars into the array parameters;
- `countSemantics` -- how the driver synthesizes JDBC per-element update counts:
  `ONE_PER_ELEMENT` (report 1 per element -- exact for INSERT) or `AGGREGATE_ONLY`
  (per-element counts are unknowable; the JDBC layer reports a no-information count
  per element).

**Invariant:** a rewriter may never move a parameter *value* into SQL text. Every
original per-row parameter must map to an element of some array parameter; values
stay server-bound. This preserves the driver's "values are never inlined" safety
property no matter which rewriter is installed, and is cheaply enforced (the
rewritten Parse must declare exactly `arrayParameterSources.length` parameters and
the driver only ever binds arrays).

### Parameter types come from the server

The driver Parses and Describes the **rewritten** statement to learn its array
parameter OIDs, then builds each array from the batch; element types are derived
from the described array OIDs (or pinned by explicit `::type[]` casts a rewriter may
emit). The driver never parses the user's SQL itself -- the rewriter owns that.
This keeps the executor dialect-agnostic. It requires a small core addition: an
array-OID -> element-codec resolution (the inverse of today's element -> array
lookup), unless rewriters pin element types via casts.

### Selection: the `rewriteBatchUsingArrays` connection property

- unset / `off` / `false` / `no` / `0` -- disabled (**default**);
- `on` / `yes` / `true` / `1` / `latest` / `default` -- the latest built-in rewriter;
- any other token -- a pinned built-in version/id, or a fully-qualified class name of
  a custom `BatchArrayRewriter`. A class name is accepted only from the connection
  `Properties`; one in the URL query fails the connection, as for
  `authenticationPluginClassName` (N2.9), because a class name is code to run.

The default binding for "on" pins to a **fixed** built-in version, not "whatever is
latest at runtime": a driver upgrade must never silently start rewriting a statement
it previously passed through verbatim (which would change counts, atomicity, and
trigger firing under the application). Parsing of the property is provided by
`BatchRewriteSetting.fromProperty`.

### Placement and phasing

The SPI, selection, and orchestration live in `postgresql-client-jdbc`, because batch is a
JDBC-only concept -- the core native API (ADR-0006) has no batch, and nothing in
core consumes this SPI. `executeBatch` consults the configured rewriter and, on a
hit, executes once via core's existing `execute(sql, List)` with the transposed
array lists, otherwise falls back to the per-element loop. Core stays unaware of
batching and keeps only the reusable primitives it already has -- binding a Java
`List` as a native array (`ParameterEncoder.encodeArray`) and array-parameterized
execute -- so no core change is needed for encoding (ADR-0002).

The shipped grammar grows in phases, each a separately versioned rewriter:

1. **v1 (first)** -- the strict single-row, all-placeholder INSERT
   (`INSERT INTO [schema.]t (cols) VALUES (?, ...)`), `ONE_PER_ELEMENT`. It declines
   (falls back) on RETURNING/generated keys, `ON CONFLICT`, any non-placeholder
   `VALUES` item, a placeholder count != column count, and array-typed columns.
2. **later** -- DELETE via `= ANY`, then UPDATE via an array join, each carrying
   `AGGREGATE_ONLY` and the documented duplicate-key / per-element-count caveats.

This ADR establishes the boundary and selection contract; the built-in rewriters and
the `executeBatch` wiring land in subsequent changes.

## Consequences

- Bulk INSERT batches become a single round-trip and a single server-side execution;
  the constant SQL text caches perfectly and only ever uses M array parameters, so
  the 65535-parameter cap and per-batch-size replanning both disappear.
- Opt-in and pinned-by-default means no behavior change unless enabled, and a driver
  upgrade never silently alters which statements are rewritten.
- The UPDATE/DELETE hazards are explicit and gated: per-element update counts are
  lost (breaking optimistic-locking row checks), and UPDATE on duplicate batch keys
  can change the final state and fire statement-level triggers once. UPDATE is
  deferred behind a later, documented, guarded rewriter.
- Dialect-specific SQL parsing stays out of the executor; advanced users can supply
  their own transform without patching the driver, and the transform is independently
  testable.
- Requires a small core addition (array-OID -> element-codec resolution) unless
  rewriters pin element types with casts.

Relates to ADR-0002 (module boundaries), ADR-0011 (type system, array codecs), and
ADR-0012 (prepared-statement and query-mode policy).
