# API review checkpoint: the extended path (Phase 11, C11.5)

The second of the two API-review checkpoints required by ADR-0006 (the first covered the
simple path in C9.5). It reviews the native API surface after the extended query protocol:
parameterized queries, parameter typing, portals/fetch size, and the result-format policy.

## Surface under review

- `CoreConnection.execute(sql, List<Object> params)` -> `PgResultStream`
- `CoreConnection.execute(sql, List<Object> params, int fetchSize)` -> `PgResultStream`
- `QueryMode` (simple / extended / extended-for-prepared / unnamed-only) config knob
- `StringType` and `ParameterTyping` (parameter type-OID policy)
- `defaultFetchSize` config knob (`defaultRowFetchSize`)
- `ResultFormatPolicy`
- the shared `PullResultStream` cursor (reused by both simple and extended executors)

## Findings and decisions

1. **One cursor, two protocols.** The simple and extended executors share `PullResultStream`
   (row lifetime, async routing, error/broken handling, drain). Confirmed: the pull cursor
   and its adapters from C9.4 work unchanged over the extended path.
2. **Parameters are `List<Object>` for now.** The native surface takes a positional parameter
   list; values are encoded text-format via the registered codecs, with the declared type OID
   following the typing policy (untyped null and codec-less values unspecified; String per
   `StringType`). This is the shape the JDBC `PreparedStatement` adapter will drive.
3. **Fetch size resumes the unnamed portal.** A positive fetch size bounds each `Execute` and
   resumes on `PortalSuspended` with a deferred `Sync`. Documented requirement: it generally
   needs an open transaction so the portal survives between batches (autocommit handling is
   Phase 13). The cursor hides the resumption from the caller.
4. **Result-format policy is a seam, text for now.** `ResultFormatPolicy` resolves to all-text
   because the codecs decode text only; the per-column binary hook consults
   `Codec.preferredFormat()` and activates once binary-capable codecs exist. No API change is
   forced by deferring binary. (Since superseded: binary-capable codecs landed under N5.5
   and the hook is live; this point records the seam as reviewed.)
5. **Query-mode knob is in place** for pooler compatibility (ADR-0013) and will gate named
   prepared statements in Phase 12; the default is extended.

## Deferred (tracked, not blocking)

- **Pipelining / batched extended messages (C11.4, epic):** sending multiple
  Parse/Bind/Execute groups before a Sync with error-boundary semantics. Not on the MVP cut
  line (batching "need not be pipelined at first"); revisit alongside JDBC batch execution
  (C23.13).
- **Binary value decoding:** the codecs and the result-format policy are structured for it;
  decoders land in a later pass.
- **Named/server-prepared statements and prepareThreshold + cache:** Phase 12.

## Outcome

No breaking changes required. The extended-path surface is accepted as the basis for
PreparedStatement; pipelining and binary transfer remain the open follow-ups.
