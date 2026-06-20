# API review checkpoint: the simple path (Phase 9, C9.5)

This is the first of the two API-review checkpoints required by ADR-0006 (the
second follows the extended-query path in Phase 11). It reviews the native API
surface as it stands after the simple-query path is complete: connect, run a
simple query, pull rows, observe session/connection state, and handle errors.

## Surface under review

- `PgConnections.connect(config[, authenticator, listener])` -> `CoreConnection`
- `CoreConnection`: `execute(sql)`, `parameters()`, `sessionState()`,
  `transactionStatus()`, `capabilities()`, `isTls()`, `channelBindingData()`,
  `isBroken()`, `isOpen()`, `close()`
- `PgResultStream`: `next()`, `currentRow()`, `metadata()`, `summary()`,
  `close()`, and the adapters `forEach`, `map`, `count`, `one`, `atMostOne`
- `Row`, `RowMetadata`/`ColumnMetadata`, `ResultSummary`, `SessionState`
- `RowConsumer`, `RowMapper`
- exception tree rooted at `PgException`

## Findings and decisions

1. **Pull-first cursor holds up.** `next()/currentRow()` map cleanly to JDBC
   `ResultSet.next()`, and the adapters are pure consumers built on the cursor
   with no second read path (ADR-0005). Kept as the fundamental primitive.
2. **Transient-row contract is now enforced, not just documented.**
   `currentRow()` throws `IllegalStateException` unless the last `next()`
   returned true. This catches the most common misuse early.
3. **Connection-busy contract is explicit.** A connection is busy until the
   result stream is drained or closed; `execute()` rejects a second query while
   busy. The stream releases the connection on close via an internal callback,
   and records the final transaction status.
4. **Broken vs reusable is a first-class distinction.** Server errors keep the
   connection reusable (drained to `ReadyForQuery`); socket/protocol failures
   mark it broken (`isBroken()`), and a broken connection skips the graceful
   `Terminate`. This is the right shape for a future pool's validate/reset.
5. **Async messages are central, not special-cased.** Notices, notifications,
   and `ParameterStatus` are handled at any valid protocol point and routed
   through the connection, which applies decoding-relevant GUC changes
   (client_encoding, TimeZone, DateStyle, standard_conforming_strings,
   integer_datetimes) to live `SessionState` before notifying the listener.
6. **`summary()` naming/timing.** Available immediately for non-row commands and
   after the rows are consumed for row-returning commands. Kept; matches the
   pull model.

## Deferred (tracked elsewhere, not blocking)

- **Multiple result sets** from a multi-statement simple query: the stream
  currently exposes the first result and drains the rest on close. Revisit when
  the JDBC `Statement` multiple-results path needs it (Phase 23).
- **Typed getters** beyond text/raw: the full codec-backed `Row` getters arrive
  with the value codecs (Phase 10); `getObject`/`get(Class)` are intentionally
  minimal for now.
- **`forEach` exception semantics** across the event SPI and consumer callbacks
  are documented as "must not block the busy connection"; no change needed yet.

## Outcome

No breaking changes required before the codecs land. The simple-path surface is
accepted as the baseline the JDBC layer will adapt; the next checkpoint
(Phase 11) revisits it once parameters, portals, and prepared statements exist.
