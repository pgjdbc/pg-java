# ADR-0016: Batch execution via multi-row VALUES rewrite

Status: Accepted

## Context

ADR-0014 gives pg-java a batch-INSERT accelerator that collapses N executions of a
parameterized `INSERT ... VALUES (?, ...)` into one array-parameterized statement
(`... SELECT * FROM unnest(?::t1[], ?::t2[], ...)`), selected by the native
`rewriteBatchUsingArrays` property. That transform is strictly better on its own
terms: the SQL text is constant regardless of batch size, it uses only M parameters
(one array per column) so it never approaches the 65535-parameter protocol cap, and
it is a single round-trip and a single server-side execution.

pgjdbc solves the same latency wall differently. Its `reWriteBatchedInserts` rewrites

```sql
-- user SQL, batched N times:
INSERT INTO t (a, b, c) VALUES (?, ?, ?)
-- pgjdbc rewrite (one execution, N tuples, N*3 scalar parameters):
INSERT INTO t (a, b, c) VALUES (?, ?, ?), (?, ?, ?), ... (N times)
```

This multi-row `VALUES` form is *not* the array form: its SQL text grows with the
batch size, it consumes N*M scalar parameters (so it must chunk to stay under the
65535-parameter cap), and it produces a different server-side query plan and prepared-
statement cache profile than the `unnest` form.

The compat layer today maps pgjdbc's `reWriteBatchedInserts` onto
`rewriteBatchUsingArrays` (see `PgPropertyMappings`). That gets a drop-in app *a*
batch rewrite, but not *the* rewrite pgjdbc would have performed: an application (or a
benchmark) that sets `reWriteBatchedInserts=true` expecting pgjdbc's observable
behavior instead gets `unnest`, with a different plan, a different parameter-count
profile, and no parameter-cap chunking. That is a compatibility gap (ADR-0004: least
surprise versus pgjdbc, divergences chosen and documented, not accidental), and it
leaves pg-java unable to reproduce pgjdbc's exact batch path for apples-to-apples
comparison.

We want both: keep the array rewrite as pg-java's preferred, superior path, and add a
faithful multi-row `VALUES` rewrite so the compat layer can map `reWriteBatchedInserts`
onto behavior that matches pgjdbc.

## Decision

Add a second, independent, opt-in batch-INSERT rewrite that expands a batched
`INSERT ... VALUES (...)` into a single multi-row `VALUES` statement, selected by a new
native connection property **`rewriteBatchUsingMultipleValues`**, and repoint the
compat layer's `reWriteBatchedInserts` translation onto it.

### The native property (in `postgresql-client-jdbc`)

`rewriteBatchUsingMultipleValues` parses exactly like `rewriteBatchUsingArrays`
(ADR-0014):

- unset / `off` / `false` / `no` / `0` -- disabled (**default**);
- `on` / `yes` / `true` / `1` / `latest` / `default` -- the latest built-in multi-values
  rewriter, pinned to a **fixed** version so a driver upgrade never silently changes
  which statements are rewritten;
- any other token -- a pinned built-in version/id, or a fully-qualified custom class name.
  As for `rewriteBatchUsingArrays`, a class name is accepted only from the connection
  `Properties`, never from the URL query.

Like `rewriteBatchUsingArrays`, it is a JDBC-only knob: `PgDriver` reads and strips it
before building the core config, so the core parser never sees it as a bogus server
runtime parameter. Its resolution, storage on `PgConnection`, and consultation from
`executeBatch` mirror the ADR-0014 plumbing.

### A sibling transform, not a reuse of the array SPI

The `BatchArrayRewriter` / `RewriteResult` SPI is array-shaped: `arrayParameterSources`
maps each original per-row parameter to exactly one array parameter, and the rewritten
SQL is independent of batch size. The multi-values form does not fit that shape -- its
output is *k* copies of the original M-scalar tuple and its text depends on the chunk
size *k*. Force-fitting it would distort the array SPI's invariants.

Instead, add a sibling transform in the same `org.postgresql.client.jdbc.batch` package that
yields a **values template**: the parenthesized single-row tuple and its M per-row
parameter slots, plus the fixed prefix (`INSERT INTO t (cols) VALUES`) and any suffix.
The executor stamps the tuple out *k* times per chunk, joined by commas, and binds the
flattened *k*M scalar parameters row-major. The two transforms share the selection
grammar (`BatchRewriteSetting`), the `CountSemantics` enum, and the
`PgConnection`/`executeBatch` dispatch pattern; they do not share output types.

**Invariant (same as ADR-0014).** A rewrite never moves a parameter value into SQL
text. Every original per-row value remains a bound `?` in some expanded tuple slot;
only the *number* of placeholders changes. Values are never inlined regardless of which
rewriter is installed.

### The 65535-parameter cap and chunking

A multi-values statement with M columns can hold at most `floor(65535 / M)` rows before
it exceeds the protocol's bind-parameter limit. The executor therefore splits a batch of
N rows into chunks of at most that many rows; each chunk is one round-trip and one
execution. This still collapses N round-trips into `ceil(N / chunk)`, the same order-of-
magnitude win, and it is the reason the transform must own chunking that the array form
never needs.

To bound prepared-statement cache churn (a distinct SQL text per distinct row count would
defeat server-prepare reuse), the executor groups chunk sizes to a small set of **power-
of-two** tuple counts, matching pgjdbc's strategy: a batch is emitted as a few statements
at power-of-two sizes (plus a remainder), so only a handful of distinct prepared plans are
ever produced regardless of batch size. This is also what makes the path faithful to
pgjdbc's observable plan-cache behavior.

### Semantics

- **Counts.** Each expanded `VALUES` tuple inserts exactly one row, so per-element update
  counts are all `1`: the transform carries `CountSemantics.ONE_PER_ELEMENT` and the JDBC
  layer reports `1` per element. This is exact and spec-correct. Note this is an
  intentional, safe divergence from pgjdbc, which reports `Statement.SUCCESS_NO_INFO` for
  rewritten inserts: reporting the exact `1` is a strict superset of information and
  cannot break a caller (e.g. optimistic-locking `count == 1` checks) that worked under
  pgjdbc's no-information count. Documented per ADR-0004.
- **Triggers.** Statement-level triggers fire once for the combined statement rather than
  once per row -- identical to the array rewrite and to pgjdbc, and documented as such.
- **Scope (v1).** The first built-in rewriter accepts only the strict single-row, all-
  placeholder INSERT (`INSERT INTO [schema.]t (cols) VALUES (?, ...)`) and declines
  (falls back to the per-element loop) on RETURNING / generated keys, `ON CONFLICT`, any
  non-placeholder `VALUES` item, and a placeholder count that does not match the column
  count -- the same decline set as the array rewriter's v1. Multi-values does not apply
  to UPDATE/DELETE; those remain array-only territory (ADR-0014).

### Interaction when both properties are enabled

`rewriteBatchUsingArrays` and `rewriteBatchUsingMultipleValues` are independent knobs, but
at most one rewrite applies to a given batch. If both are enabled, the **array rewrite
takes precedence** -- it is strictly better and never hits the parameter cap -- and the
driver emits a one-time warning that the multi-values setting is superseded. This keeps
the outcome deterministic and steers users toward the better path while honoring an
explicit array opt-in.

### Compat mapping

`PgPropertyMappings` changes the `reWriteBatchedInserts` entry to map onto
`rewriteBatchUsingMultipleValues` (boolean value translated to `on`/`off`), superseding
the current mapping onto `rewriteBatchUsingArrays`. Rationale: `reWriteBatchedInserts` is
pgjdbc's multi-values feature, so the compat layer should deliver the behavior-faithful
analogue -- same SQL shape, same parameter-cap chunking, same power-of-two plan-cache
profile -- which is what a drop-in application asked for. Users who want pg-java's superior
array rewrite opt into it explicitly with the native `rewriteBatchUsingArrays` property;
the compat property no longer silently redirects them to it.

## Consequences

- The compat layer faithfully reproduces pgjdbc's `reWriteBatchedInserts`: a drop-in app,
  and a benchmark, get pgjdbc's actual batch path (multi-row `VALUES`, chunked at the
  parameter cap, power-of-two plan reuse) rather than a differently-shaped substitute.
- pg-java keeps two batch accelerators with a clear story: `rewriteBatchUsingArrays` is the
  preferred, cap-free, constant-SQL path (ADR-0014); `rewriteBatchUsingMultipleValues` is
  the pgjdbc-faithful path selected by the compat property. Both are opt-in, default off,
  and pinned-by-default, so no behavior changes unless enabled and an upgrade never alters
  which statements are rewritten.
- The multi-values path must own concerns the array path avoids: parameter-cap chunking and
  power-of-two statement sizing. These live in the executor for this transform only; the
  array path stays cap-free.
- Per-element INSERT counts remain exact (`1` each), a safe, documented improvement over
  pgjdbc's `SUCCESS_NO_INFO`. Statement-level triggers fire once, as with any batch rewrite.
- With both properties on, the array rewrite wins and the multi-values setting is warned as
  superseded, keeping the behavior deterministic.
- The compat mapping for `reWriteBatchedInserts` moves off `rewriteBatchUsingArrays`; this
  revises the mapping introduced alongside ADR-0014.

ADR-0021 refines how the chunks are executed: they run over a single pipelined `Sync`
(one round trip, one implicit transaction) rather than a blocking round trip per chunk,
which also changes the mid-batch failure behavior from per-chunk partial commit to
all-or-nothing.

Relates to ADR-0014 (sibling array-parameter batch rewrite), ADR-0004 (compatibility
contract and documented divergences), ADR-0002 (module boundaries), ADR-0012
(prepared-statement and query-mode policy), and ADR-0021 (single-Sync chunk execution).
