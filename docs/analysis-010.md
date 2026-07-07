# pg-java allocation reduction: task list (updated)

Hot paths reviewed end to end: JDBC `PgPreparedStatement.execute()` -> `CoreConnection.executeCached/executePreparedInternal` -> `ParameterEncoder` -> `ProtocolEncoder`/`FrameWriter` on the way out, and `WireChannel.next()` -> `FrameReader`/`ProtocolDecoder` -> `PullResultStream`/`SimpleRow` -> `PgResultSet` on the way back. The big-ticket items (framing buffer reuse, zero-copy `DataRow` views, encoder reuse, `fillFrom` direct reads) are already done. What remains is a long tail of small per-query allocations. Where a steady-state `select-1` op's ~1,560 B went at baseline:

- **~350-800 B: RowDescription decoded on every execute.** Even on the named prepared-statement path, `executePreparedInternal` sends `Describe.portal("")` per execute, so the server sends `RowDescription` every time: a `String` per column name, a `FieldDescription` per column, the array + `List.of` wrapper, the `RowDescription` record, then `SimpleRowMetadata.of`'s `ArrayList`, N `SimpleColumnMetadata`, `List.copyOf`, and the metadata object. ~350 B for 1 column, ~800 B for 4 (most of the select-by-id gap). -> tasks 1 (done), 7 (done), 15
- **~300-400 B: per-message `Frame` + `PgReadBuffer` records.** Every backend message (5+ per query, 1-2 per row) allocates both. -> task 2
- **~70 B/row: `DataRow` record + two `int[]`.** -> task 3
- **~150-250 B: frontend message records + encoding scratch.** `Bind`/`Describe`/`Execute` records, the `send(...)` varargs array, `getBytes()` inside `writeCString`, format vector recomputed per execute. -> tasks 4, 5 (done), 7 (done)
- **~150 B: JDBC/encoder glue.** `boundParameters()` list copies, `Encoded` + `new int[0]`, per-stream `ExtendedQueryResultStream` + `SimpleRow`, `CommandComplete` tag `String` + `OptionalLong` boxes, getter boxing. -> tasks 6 (a/b done), 8, 9 (done), 11 (done), 13

## Status and priority at a glance

| # | Task | Complexity | Impact | Status / wave |
| ---: | --- | ---: | --- | --- |
| 5 | Message singletons, fixed-arity send | Low | Medium | **DONE** |
| 6a/6b | `Encoded.EMPTY`, shared `int[0]`, `Object[]` overloads | Low | Medium | **DONE** (6c deferred to task 10 wave) |
| 7 | Cache result-format vector per prepared statement | Low | Low-Med | **DONE** |
| 9 | `CommandComplete`/summary/`ReadyForQuery` reductions | Low | Low-Med | **DONE** |
| 12 | Micro-fixes bundle | Low | Low | **DONE** |
| 13 | Command-only fast path (no `SimpleRow`/stream machinery) | S/M | Med/High | **13a DONE**; 13b Wave 2 (with 1) |
| 1 | Skip `Describe` on named prepared executes | Medium | **High** | **DONE** |
| 11 | Primitive row accessors (no boxing) | Medium | High | **DONE** |
| 14 | Binary decode paths + direct `BigDecimal` | M/L | High | **DONE** |
| 17 | JDBC getter lambda cleanup, direct temporal getters | Small | Low/Med | **DONE** |
| 2 | Flyweight `Frame`/`PgReadBuffer` | Medium | High (rows) | Wave 4 |
| 3 | Reusable `DataRow` arrays | Medium | Med-High (rows) | Wave 4 |
| 8 | Pool per-connection stream/row objects | Medium | Medium | Wave 4 |
| 15 | Flatten `SimpleRowMetadata` to arrays | Medium | Medium | Wave 4 |
| 6c | Write-through codec API (direct-to-buffer params) | Large | High | Wave 5 |
| 10 | Stream batch Binds; cached rewrite templates | High | Med-High (batch) | Wave 5 |
| 16 | COPY: slice writes, direct COPY OUT streaming | S/M | Low/Med | Wave 6 |
| 4 | Outbound string-encoding caches (SQL bytes, parser LRU) | Low-Med | Medium | Opportunistic |

---

**1. Skip `Describe` on named prepared-statement executes; reuse the prepare-time metadata. (High impact; Medium complexity) -- DONE**
`executePreparedInternal` now sends only `Bind + Execute + Sync` (no portal `Describe`), so the server returns no per-execute `RowDescription`; `ExtendedQueryResultStream` gains a describe-skipped prime path seeded with the statement's execute-time metadata that stops at `BindComplete` for a row result or reads on to `CommandComplete` for a command-only one. Wrinkles handled: (a) the skipped Describe was a *portal* Describe, whose `RowDescription` reflected the Bind's chosen formats, so the seeded metadata is the prepare-time statement metadata adjusted to this Bind's result formats (`SimpleRowMetadata.withResultFormats`, cached on `CorePreparedStatement` as `executeMetadata`) -- binary columns still decode correctly; (b) the `0A000` stale-plan re-prepare still fires because the error surfaces during priming and propagates to `executeCached`; search_path stays in the cache key. Command-only statements route through the task 13a no-row path (no transient row allocated). The unnamed fast path keeps its portal Describe (columns unknown at Bind time). Validated end to end including PgBouncer transaction mode (`PgBouncerPreparedStatementIT`, `StatementCachingIT`, `PreparedStatementLifecycleIT`, `OidBinaryDecodeIT`). Note: task 13b (a dedicated no-row execution helper that skips the stream object entirely) is still open. Biggest single win on select-1/select-by-id/prepared/mixed.

**2. Make `Frame`/`PgReadBuffer` flyweights in the decode path. (High impact; Medium complexity)**
`FrameReader.nextTypedFrame()` allocates a `Frame` record and `Frame.payloadReader()` a `PgReadBuffer` for every message. Both are strictly transient (the transient-frame contract is already documented), so the reader can own one mutable frame-cursor object re-pointed per message (fields: type, buf, offset, length, position) and hand that to `decodeBody`. For the hottest messages (`DataRow`, `CommandComplete`, `ReadyForQuery`, `BindComplete`, `ParseComplete`, `RowDescription`) decode directly from the cursor with no intermediate. Saves ~2 objects x 5+ messages per query and 1-2 per row (helps select-rows most). Touches the protocol module's public seam; single-threaded-per-connection makes it safe. Audit that no decoder retains the cursor.

**3. Reuse `DataRow` column-index arrays across rows. (Medium-high impact; Medium complexity)**
Rows are already transient (ADR-0005: valid only until the next `next()`), yet each `DataRow.decode` allocates a record + two `int[]`. Stage it: (i) combine offsets/lengths into one `int[]` of pairs (halves the arrays, independent of the rest); (ii) a `MutableDataRow` owned by the decoder or `PullResultStream`, arrays grown to the max column count seen and re-filled per row, with `SimpleRow` reading it directly. Combined with task 2 this makes steady-state per-row allocation ~zero except values the user materializes -- select-rows (744 vs 357 B/op) mostly closed. Verify nothing retains a `DataRow` past `next()` (`MaterializedResultStream.drain` and `bufferKeys` copy values out already); add tests that read a value, advance, and check retained returns (e.g. `getBytes()`) stay independent.

**4. Stop re-encoding strings on the outbound hot path. (Medium impact; Low-Medium complexity)**
(a) `PgWriteBuffer.writeCString(String)` calls `s.getBytes(UTF_8)` -- add an ASCII fast path writing chars directly into the buffer with a `getBytes` fallback for non-ASCII. (The empty-string special case and cached statement-name bytes landed with task 5.) (b) Cache encoded SQL bytes per cached statement (pgjdbc's `CachedQuery` equivalent) so the unnamed path -- `Parse` per execute below the prepare threshold, and the insert/update workloads -- stops re-encoding the SQL string every op. (c) A small LRU of `sql -> ParsedSql` on the JDBC connection helps apps that re-`prepareStatement` per query (prepared workloads parse at construction, so this only helps statement-churny callers).

**5. Eliminate frontend message-record + varargs churn per execute. (Medium impact; Low complexity) -- DONE**
Cached `Describe.UNNAMED_PORTAL` / `Execute.UNNAMED_UNLIMITED` singletons (factories return them for the empty-name case) and added fixed-arity `send`/`append` overloads to `WireChannel` so the Bind/Describe/Execute/Sync sequence encodes without a varargs array. Cached statement-name bytes and the `writeCString("")` special case landed here too. The "encode Bind directly into the FrameWriter" piece was deliberately left for the 6c/10 wave. Follow-up when task 1 lands: cache the bounded-fetch `Execute("", fetchSize)` instance in the result stream rather than allocating one per `PortalSuspended` resumption.

**6. Trim `ParameterEncoder` and JDBC parameter plumbing. (Medium impact; Low complexity) -- 6a/6b DONE; 6c deferred to task 10 wave**
(a) DONE: shared empty format-code constant; `Encoded.EMPTY` for zero-parameter executes. (b) DONE: `Object[]`-taking core overloads replacing `boundParameters()`'s `new ArrayList<>(Arrays.asList(parameters))` (array not mutated during the synchronous `send`; parameter-missing validation stays in the JDBC layer). (c) Deferred: `Codec.encodeTextTo(PgWriteBuffer)` write-through API so values go straight into the wire buffer, removing the per-parameter `byte[]` and the `byte[][]` holder -- the batch/insert win; see tasks 10 and the binary-parameter option there. (d) Remaining here: the batch plumbing still wraps each set (`List<List<?>>`, `Arrays.asList` per set in `addBatch`/`executeBatch`) -- switch to `List<Object[]>` / `Object[][]` end to end; the per-set `Arrays.copyOf` snapshot is required for correctness, the list wrappers are not.

**7. Cache the result-format vector per prepared statement. (Low-Medium impact; Low complexity) -- DONE**
`executePreparedInternal` recomputed `columnTypeOids(statement.resultMetadata())` (fresh `int[]`) and `resultFormatPolicy.forColumns(...)` (another `int[]` + registry lookups) on every execute, though both are pure functions of the statement's metadata and the fixed registry. Computed once when the `CorePreparedStatement` is created and stored as `resultFormatCodes`; `executePreparedInternal` now reads the cached array when building the `Bind`. The format-adjusted metadata variant stays with task 1.

**8. Reuse the per-connection stream/row objects. (Medium impact; Medium complexity)**
Each execute allocates an `ExtendedQueryResultStream` (~10 fields of state) plus a `SimpleRow`. The connection-busy contract means at most one live stream per connection, so both can be pooled on `CoreConnection`: `reset(metadata, fetchSize, disarm)` on a reusable stream, a long-lived `SimpleRow` re-pointed per stream. Guard use-after-close (mostly present via `closed`); add tests. Optionally reuse `PgResultSet` per `PgStatement` -- pgjdbc allocates one per execute too, so that part is parity-plus; do last.

**9. Reduce decode-side small objects for the command tail. (Low-Medium impact; Low complexity) -- DONE**
`CommandComplete.decode` matches the wire bytes against a set of interned common tags (`SELECT 0`/`SELECT 1`, `INSERT 0 1`, `UPDATE 1`, `DELETE 1`, `BEGIN`, `COMMIT`, `ROLLBACK`) via a new `PgReadBuffer.consumeCStringIfEquals`, returning the interned instance with no tag `String`, record, or `Parsed` allocation; the existing string parser stays the fallback for every other tag. (The uncommon case still reads the tag `String` eagerly -- deferring it would mean retaining the payload bytes, which the transient-frame contract makes a copy anyway; the byte-level fast path covers the allocation-sensitive common tags.) `SimpleResultSummary` now stores the affected-row/insert-oid state as primitives (`boolean hasAffectedRows; long affectedRows; boolean hasInsertOid; long insertOid`) and materializes `OptionalLong` only in the public accessors; it caches one summary per interned `CommandComplete`, `ResultSummary.affectedRowsOrElse(long)` was added, and the JDBC update-count path reads the primitive count through it. `ReadyForQuery.decode` returns one of three interned instances keyed on the status byte (an unknown byte still allocates; moot if task 2 removes the record entirely).

**10. Stream batch Binds instead of materializing `Encoded[]` up front. (Medium-high impact for batches; High complexity)**
`executeBatch` encodes *all* parameter sets into `Encoded` records (each `int[]` + `byte[][]` + per-value `byte[]`) before sending anything, then allocates a `Bind` + `Execute` record per item and a `"pgjava_b" + counter` name string per run. With the write-through codec API from 6c, encode each set directly into the wire buffer as its window is appended, keeping only the type-OID profile per run for the `Arrays.equals` grouping (needs a cheap OID-only pre-pass -- feasible since resolution is class-based). Reuse the run's statement-name bytes. The byte-budget windowing currently needs `boundByteSize(encoded)` before sending -- restructure to check wire-buffer length as items append. Two additions: (a) **binary parameter encoding** for known prepared parameter OIDs (`int2/int4/int8/float4/float8/bool`, possibly `uuid/date/timestamp`) skips decimal formatting entirely and shrinks wire bytes -- keep the declared OIDs consistent with the statement-cache key; (b) **rewrite mode**: cache the rewrite plan / `ValuesTemplate` (and its `SqlParser.parse` output) per prepared statement instead of rebuilding during execution. Targets batch-insert (1,546 vs 574) and, once 6c lands, insert/update/returning too. Keep protocol-sequencing tests around partial failure (`PgBatchException` counts), generated keys, and update counts.

**11. Add primitive-returning row accessors to avoid boxing. (High impact with task 14; Medium complexity -- API design) -- DONE**
`Row` gained `getIntPrimitive`/`getLongPrimitive`/`getDoublePrimitive`/`getBooleanPrimitive` (returning `0`/`false` for SQL NULL, paired with `isNull` for null-vs-zero); `SimpleRow`'s boxed getters now delegate to them. `PgResultSet.getInt/getLong/getShort/getByte/getFloat/getDouble/getBoolean` route through primitive readers that track `wasNull()` via `isNull(col)`, so a caller reading many numeric columns allocates no `Integer`/`Long`/`Double`/`Boolean`. Text int/long keep the direct `AsciiNumbers` parse; text bool decodes the single canonical byte without a `String`; text double still parses a `String` (Double has no byte parser) but no longer boxes. `MaterializedResultStream`'s buffered row implements the primitives by unboxing its pre-decoded values.

**12. Micro-fixes, opportunistic. (Low impact; Low complexity) -- DONE**
(a) DONE: `PullResultStream.checkValueLengths` reads `dataRow.columnLength(i)` directly and skips NULLs by length instead of allocating a `ByteSlice` per non-null column per row, and resolves the connection's `SizeLimits` once into a field instead of per row. (b) DONE: `PgStatement` caches the query-timeout `Duration`, rebuilding it only when `setQueryTimeout` changes the seconds, so `applyQueryTimeout` stops calling `Duration.ofSeconds(...)` every execute (`armQueryTimeout`'s per-query lambda + `ScheduledFuture` remains the unavoidable cost of `setQueryTimeout`; pgjdbc pays similarly). (c) DONE: `SimpleRowMetadata.of` fills an exact-sized array once and wraps it with `List.of(array)` instead of growing an `ArrayList` then `List.copyOf`-ing it (superseded by task 15 when it lands; moot on the named path after task 1).

**13. Command-only execution fast path. (Medium/High impact; S/M complexity) -- 13a DONE; 13b Wave 2**
`update` at 1,248 vs pgjdbc's 216 B/op is almost entirely fixed overhead: a command-only statement should need no row or metadata machinery. Two parts: (a) DONE: `PullResultStream.start()` now constructs the `SimpleRow` only when the result has columns and did not already end during `prime()`, so no-RETURNING INSERT/UPDATE/DELETE and empty queries no longer allocate one for nothing; `next()` dereferences the row solely after a DataRow, which cannot arrive in either skipped case, so leaving it null is safe. (b) add a dedicated core no-row execution helper that drains straight to `CommandComplete` + `ReadyForQuery` and returns the update count, skipping the stream object entirely, used from `executeUpdate()` paths where the statement is known command-only (knowable from prepare-time metadata once task 1 lands). Keep the generic stream path for `execute()`, which must handle either shape; JDBC `execute()`/`executeUpdate()` semantics must stay exact.

**14. Binary decode paths and a direct `BigDecimal` path. (High impact; M/L complexity -- lands with task 11) -- DONE**
`SimpleRow`'s primitive accessors read binary `int2/int4/int8/oid` straight from the payload bytes (`oid` unsigned; `getIntPrimitive` keeps the int-range overflow check and message) and `float4/float8` straight from the IEEE bytes, with binary `bool` read as its single 0/1 byte -- no codec object, no stringify-reparse. Other binary types keep the codec/`getString` fallback. `PgResultSet.getBigDecimal` no longer forces a text round-trip for a binary numeric column: the numeric codec already yields a `BigDecimal`, so `getObject` returns it directly, and exact-integer natural types convert without a `String`; `float`/text values keep the `new BigDecimal(getString().trim())` path so the decimal-string semantics are unchanged. Validated end to end (`OidBinaryDecodeIT`, pgjdbc-compat suite).

**15. Flatten `SimpleRowMetadata` to parallel arrays. (Medium impact; Medium complexity)**
Metadata is object-heavy: `ArrayList` + `SimpleColumnMetadata` per column + copied immutable list + lazy lookup maps. Acceptable once per prepared statement (task 1's world), still costly for the simple protocol, the unnamed path, and first executions. Store internally as `String[] names; int[] typeOids; int[] typeModifiers; int[] tableOids; short[] formats; ...`, materializing `ColumnMetadata` objects lazily only when the public `columns()` API is called; hot row-access paths (`SimpleRow` format/OID lookups) read the arrays directly. Keep name lookup lazy; keep the flattening internal so no public API changes.

**16. COPY: avoid slice copies, direct COPY OUT streaming. (Low/Medium impact; S/M complexity)**
Already near pgjdbc (935 vs 867; 128 vs 56), but: compat `CopyIn.writeToCopy(byte[], off, len)` copies the slice with `Arrays.copyOfRange` before writing -- add `PgCopyInStream.write(byte[], int, int)` and route through it; `CopyManager.copyIn(sql, InputStream, int)` allocates a transfer buffer per operation -- reuse when the manager object is reused; for COPY OUT, `CopyData.decode` copies the payload into a retained `byte[]`, which `readFromCopy()`'s pgjdbc contract requires but `copyOut(sql, OutputStream)` does not -- add a direct-to-`OutputStream` path writing from the transient protocol payload. Preserve pgjdbc compatibility for APIs that return owned `byte[]`.

**17. Clean up JDBC getter lambdas; direct temporal getters. (Low/Medium impact; Small complexity) -- DONE**
The temporal getters no longer build a capturing `() -> row.getString(col)` supplier per call: `toDate/toTime/toTimestamp` take `(Row, col)` and call `row.getString(col)` directly in the fallback branch, and `getDate/getTime/getTimestamp` use static non-capturing `RowReader` constants (`DATE_READER`/`TIME_READER`/`TIMESTAMP_READER`), so a temporal read allocates no lambda; the text form stays a lazy fallback decoded only when the codec yields a non-`java.time` value. (The deeper "add direct `getDate/getTime/getTimestamp` row methods that skip `Object` conversion" is left out: `getObject` already returns the natural `java.time` value, so the remaining cost is a cheap `switch`, not an allocation.)

---

## Sequencing (updated)

**Done:** 5, 6a/6b, 7, 9, 12, 13(a), 1, 11, 14, 17. (~150-250 B/op of the frontend-record + parameter-glue buckets, plus the per-execute result-format vector, the command-tail small objects, the per-row/per-execute micro-allocations, the transient row on command-only results, the per-execute `RowDescription` on named prepared statements, and the wrapper boxing + binary stringify-reparse on the value-getter surface; re-baseline the bench so wave 4's estimates are honest.)

**Wave 1 -- finish the quick fixed-overhead wins: COMPLETE (9, 12, 13(a)).** Each was a small, low-risk diff. `update` is the canary for this wave and the next.

**Wave 2 -- the big one: task 1 DONE.** 13(b) (a dedicated no-row execution helper that skips the stream object entirely, now that task 1 makes command-only statements knowable at execute time) remains open and can ride into a later wave. Task 1 shipped with its own integration tests including PgBouncer transaction mode; expect the largest single drop on select-1/select-by-id/prepared/mixed.

**Wave 3 -- value decoding: COMPLETE (11 + 14 + 17).** Landed together on the shared getter surface; validated end to end including the pgjdbc-compat suite. Improves select-by-id, returning, types, mixed, and the read side of select-rows.

**Wave 4 -- flyweight decode path:** 2, 3, 8, 15, one at a time with the allocation benchmarks re-run per step (they share the transient-lifetime contract). This is where select-rows closes.

**Wave 5 -- parameters and batch:** 6c then 10 (6c gates the biggest part of 10, including binary parameters and the incremental windowing). Plus 6(d)'s batch plumbing and the cached rewrite templates.

**Wave 6 -- polish:** 16 (COPY), 4 (outbound string caches -- can also be slotted opportunistically anytime).

## Measurement and definition of done

Re-run the allocation bench before/after each wave across all workloads. Gauges: `update` = fixed per-execute overhead, `select-rows` = per-row decoder, `types` = typed getter/conversion. Validate the accounting with an async-profiler alloc / JFR `ObjectAllocationSample` profile on select-1 and select-rows before wave 1 -- the estimates above are from code reading, and a 10-minute profile will rank the waves with real numbers and catch anything missed (e.g. allocations inside `SocketTransport` or TLS buffers).

First milestone: `update` < 500 B/op, `select-1` < 900, `prepared` < 1,000, `select-rows` < 500; no throughput regression; full test suite (including PgBouncer ITs) green. Waves 1-4 should bring select-1 from ~1,560 B into the 500-700 B range, at or near pgjdbc parity.

## What not to optimize

Not the compat layer (the allocation table shows native and compat are equivalent). Not SQL parsing for prepared workloads (it happens at statement construction, not per execute -- exceptions are statement-style execution and batch rewrite planning, covered in tasks 4 and 10). Not unavoidable user-visible allocations: the `String` from `getString()`, `byte[]` from `getBytes()`, `BigDecimal` from `getBigDecimal()`, temporal objects from JDBC APIs. The goal is removing internal allocations that happen even when the caller asks for primitives or command counts.
