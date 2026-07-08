# analysis-011 -- code-review follow-ups

Source: `scratch/analaysis-20260708.md` (external due-diligence report). This file
tracks the findings that survived a code-level re-review, ordered from simplest/
safest to most complex/risky, plus the ones we are deliberately not acting on.

Only findings that are actual code defects (or cheap code fixes) are scheduled
below. The report's plan/process/checkbox findings (F6, F7, F9, F10) are listed
under "Not doing (now)" -- they are accurate but are plan-bookkeeping or
infrastructure work, not code changes.

## Correction to the source report

- **F1's "OOM" framing is overstated.** The pre-resolved `Deferred[]` holds
  *references* to the caller's parameter objects (`slots[]`), not encoded copies,
  and the caller already retains all of them in the `List<Object[]>` it passed in.
  The real cost is per-row wrapper allocation (a `Deferred`, a `WriteThroughValues`,
  and a few small arrays per row) retained until the first flush -- constant-factor
  GC pressure on huge batches, not a second copy of the data. Fix is still worth
  doing; severity is "GC pressure," not "OOM on data we forced into heap."

---

## Scheduled work (simplest -> riskiest)

### F11 -- stale `ParameterEncoder` class doc (trivial, doc-only)

- Location: `pg-java-core/.../core/ParameterEncoder.java:18-19`.
- Problem: class Javadoc says "All parameters are sent in text format for now;
  binary parameter encoding is a later refinement," but `parameterFormatCodes`
  (`:118-136`) and `WriteThroughValues.writeValue` (`:198-206`) now select binary
  for codecs that `prefersBinaryParameter()`.
- Fix: rewrite the paragraph to describe the current mixed text/binary path.
- Risk: none (comment only).

### F8 (partial) -- compat `cancelQuery()` (trivial, safe)

- Location: `pg-java-pgjdbc-compat/.../org/postgresql/PgConnectionImpl.java:220-221`.
- Problem: `cancelQuery()` throws `SQLFeatureNotSupportedException`, even though
  `CoreConnection.cancel()` (`CoreConnection.java:1345`) already implements
  out-of-band cancellation.
- Fix: delegate `cancelQuery()` to `core().cancel()`.
- Scope note: only `cancelQuery` is thin. `setPrepareThreshold`/`getPrepareThreshold`
  and `setDefaultFetchSize`/`getDefaultFetchSize` have no runtime core knob today
  (both come from immutable `PgConnectionConfig`); `addDataType` needs custom
  `PGobject` mapping. Those stay deferred (see "Not doing").
- Risk: low.

### F4 -- `reset()` leaves client-side `search_path` stale (low)

- Location: `CoreConnection.java:825-831` (`setSearchPath`), `:852-862` (`reset`),
  key read at `cacheKey` `:308-318`.
- Problem: `setSearchPath` records `runtimeParameters["search_path"]`, but `reset()`
  runs `DISCARD ALL` and clears the statement/type caches + warnings -- it never
  clears `runtimeParameters`. PostgreSQL does not report `search_path` via
  `ParameterStatus`, so nothing repopulates it. After a pool `reset()`,
  `parameters()` / `getParameterStatus("search_path")` and new cache keys reflect
  the pre-reset value.
- Fix: in `reset()`, after `DISCARD ALL`, drop driver-tracked entries that the
  server does not report via `ParameterStatus` (at least `search_path`). Server-
  reported params keep flowing via `applyParameterStatus`, so only the driver-
  tracked ones need clearing.
- Risk: low. Watch: do not clobber server-reported ParameterStatus values that
  legitimately live in the same map.

### F3 -- failed batch window orphans its per-run named statement (low-medium)

- Location: `CoreConnection.java:556-568` (inside `executeBatch`).
- Problem: `Close.statement(name)` is piggybacked only on a run's last *successful*
  window; when a window errors, the code throws `PgBatchException` before appending
  the Close, so `pgjava_bN` lingers server-side until reset/close.
- Fix: on batch error, after the window has drained to ReadyForQuery, if the
  transaction state is usable (not `FAILED`) issue a best-effort
  `Close.statement(name)` + `Sync` before throwing. If the transaction is failed,
  leave it -- reset/rollback will clear it.
- Risk: low-medium. Must not disturb the drained-to-ReadyForQuery invariant or the
  prefix update counts carried by `PgBatchException`.

### F2 -- prepared statement leak on busy `deallocate` (medium)

- Location: `CoreConnection.java:643-655` (`deallocate`); callers at `:297`
  (0A000 re-prepare), `:356` (cache-invalidation), `:369` (cache eviction).
  Tracked upstream as N1.14 (`docs/plans/overall.md:1355-1367`).
- Problem: `deallocate` early-returns without sending `Close` when
  `busy || listening`. If a statement is evicted/invalidated while a result stream
  is open, the server-side named statement is never freed until reset/close.
- Fix: add a deferred-deallocation queue (set of statement names). When `deallocate`
  cannot send because the connection is busy, enqueue the name instead of dropping
  it. Drain the queue when the connection next returns to idle (e.g. at the start of
  the next `deallocate`/query submission, or in `onQueryComplete`), before accepting
  the next query. Skip/clear the queue on `reset()`/close since the server already
  drops everything there.
- Risk: medium. Must not send `Close` mid extended-query exchange; drain only at a
  true idle boundary. Guard against draining while `listening`.

### F1 -- `executeBatch` resolves the whole batch up front (medium, riskiest)

- Location: `CoreConnection.java:502-583`; allocation at `:517-520`.
- Problem: builds `ParameterEncoder.Deferred[n]` for the entire batch before the
  first network write. Per-row wrapper objects are retained until the batch drains.
- Fix direction: make resolution incremental. Resolve lazily as each run/window is
  built rather than all `n` up front, keeping a bounded look-ahead. Constraint to
  preserve: the type-OID *run* grouping (`:528-533`) needs to know where the current
  profile run ends, but that only requires looking ahead within the current run, not
  resolving the whole batch.
- DONE. Implementation: one-set look-ahead (`carried`). Set 0 is resolved *before*
  `busy = true`, so a homogeneous batch (the common case, where every set resolves the
  same way) still fails fast before any send. Only the current window's parameters are
  live; each set is dropped once its Bind is written (write-through). Behavior change,
  now covered by tests: a resolution error on a *later, differently-typed* set surfaces
  mid-batch -- as the original error when nothing committed yet, or as a
  `PgBatchException` carrying the committed prefix counts when earlier windows already
  committed (mirrors a mid-batch server failure). The elaborate capped-run-buffer
  fallback the report floated is intentionally not implemented (see "Not doing").
- Risk: medium/highest of this set -- touched the batch state machine, error timing,
  and the run/window boundaries. Batch tests green before and after.

---

## Not doing (now)

- **F1 full "bounded run buffer + fall back to more named statements" scheme.** We
  will do incremental resolution but not the elaborate capped-run-buffer fallback the
  report floats; it is not justified until a measured batch-memory problem exists.
- **F5 -- cross-connection type-cache invalidation.** Same-connection DDL and DISCARD
  already invalidate; out-of-band DDL requiring manual `invalidateTypes()` is an
  explicit, already-documented contract (`CoreConnection.java:140-163`,
  `SessionCommands.java:20-42`). No code change; at most an ADR-0011 wording
  reconciliation, deferred.
- **F8 remainder -- `setPrepareThreshold`/`getPrepareThreshold`,
  `setDefaultFetchSize`/`getDefaultFetchSize`, `addDataType`.** These need new mutable
  core runtime knobs (threshold/fetch size come from immutable config today) or custom
  `PGobject` mapping. Out of scope for this pass; keep throwing until the core knob
  exists.
- **F12 -- notification/warning collection races.** `warnings`/`notifications` are
  non-thread-safe, but concurrent access only happens if the caller violates the
  documented single-thread-per-connection contract while a background listener runs.
  We are not adding hot-path locking; if anything this is a doc note. Deferred.
- **F6 -- C2.14 wire-corpus checkbox honesty**, **F7 -- N3.5/C23.15 conformance
  wording**, **F9 -- pgjdbc harness actually running tests**, **F10 -- ratchet the
  0.20 JaCoCo gate.** All accurate, but they are plan-bookkeeping (F6/F7),
  test-infrastructure (F9), or CI-policy (F10) work, not code defects. Tracked here
  for the record; not part of this code pass.
