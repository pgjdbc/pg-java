# Cleanup backlog 001 -- main-source quality review

Quality-only review of the main (non-test) source across the production modules
(`pg-java-core` 126 files/15.5k lines, `pg-java-protocol` 66/3.4k, `pg-java-jdbc` 47/12k,
`pg-java-pgjdbc-compat` 54/5.7k, plus a light pass over `pg-java-bench`; JDK 21).
Each item is a candidate task: better abstractions, interfaces, naming, de-duplication --
**no functional changes**. Line numbers are as of the review date (2026-07-13) and will
drift.

Status (2026-07-28): worked through -- 50 of 55 items done, each with a
*(Done: ...)* note recording what was actually done or why it was declined. The
five still open (C4, C9, P3, P10, P12) are also tracked in `docs/follow-up.md`,
so this file can stay a dated record.

Alignment with existing project direction:

- **ADR-0020 / milestone N7.3** (API lockdown) already prescribes the biggest structural
  items: internal packages, qualified exports, interface extraction for
  `PgPipeline`/COPY/`PgLargeObject`/`CorePreparedStatement`. Findings C4 and J10 feed it.
- **ADR-0002** layering is clean and enforced by `module-info` -- no violations found.
- `docs/follow-up.md` tracks functional/test debt; nothing here duplicates it.

Spot-verified during review: the dead eager-encode path (only its own unit test calls it),
the duplicated pg_class catalog query, `SqlParser` having no consumer outside jdbc,
the PGProperty/PgPropertyMappings default divergence, the duplicated `zoneOf(Calendar)`,
and the Calendar-dropping label getters (see "Bug found in passing").

## Bug found in passing (behavior change -- not part of this backlog)

- [x] **`PgResultSet` label+Calendar getters ignore the Calendar.**
  `getDate/getTime/getTimestamp(String, Calendar)` (`PgResultSet.java:874-886`) delegate
  to the *non*-Calendar index forms, so the caller's zone is dropped; the index+Calendar
  forms (:668-683) honor it. Fix is one line each (`getDate(findColumn(label), cal)`),
  but it changes results for tz-sensitive reads, so it needs a regression test and is
  tracked here only for visibility.

## Cross-cutting themes (highest leverage)

- **T1 -- Decompose the two god classes.**
  `CoreConnection` (1950 lines: statement cache, batch executor, tx/savepoints, GUC
  tracking, LISTEN/NOTIFY thread, large objects, COPY, query-timeout, cancel, codec
  resolution) and `PgResultSet` (1914 lines: cursor mgmt, ~200 getters, temporal
  conversion, updatable-RS engine, refcursor opening). Extract cohesive collaborators:
  core -> `StatementCacheManager`, `BatchExecutor`, `QueryTimeoutController`,
  `NotificationListener`, `TransactionController`; jdbc -> `UpdatableResultSetSupport`,
  `JdbcTemporals`.
- **T2 -- One SQL lexer.** Three independent PostgreSQL lexical scanners:
  `SqlParser` (jdbc, :138-270), `InsertShape.tokenize` (jdbc/batch, :182-327), and
  quote-walking in core (`ConnectionStringParser`, `ScalarCodecs.CompositeText`).
  `SqlParser` additionally re-walks the same grammar in five methods internally.
  Extract shared skip-string/skip-comment/skip-dollar-quote primitives; express
  `SqlParser`'s five entry points over one token cursor.
- **T3 -- One boolean-token parser.** The `t/true/1/y/yes/on` set is re-coded in
  `ScalarCodecs.BoolCodec`, `SimpleRow.getBoolean`, `ConnectionStringParser`,
  `PgPreparedStatement.toBoolean` -- and `MaterializedRow.getBoolean` uses
  `Boolean.valueOf`, accepting a *different* token set (drift hazard). One
  `PgBooleans.parse` helper, called everywhere.
- **T4 -- API surface per ADR-0020.** `PgConnection` (interface) has 11 methods while
  `CoreConnection` exposes ~50 publics reached by downcast; `core.codec`/`core.transport`
  are exported but unconsumed in-repo; `SqlParser` is public with no external consumer.
  Execute the already-proposed tiering (internal packages + qualified exports +
  interface extraction) as N7.3.
- **T5 -- Single-source the drift-prone catalogs.**
  (a) compat `PGProperty` vs `PgPropertyMappings`: two hand-maintained property tables
  whose defaults already disagree (`connectTimeout` "10" vs null; `sslResponseTimeout`
  "5000"/supported vs UNSUPPORTED) -- derive one from the other.
  (b) Three OID catalogs: `protocol.Oids` (source of truth), `core.Oids` (deliberate
  compile-checked re-export), compat `org.postgresql.core.Oid` (~90 hard-coded literals
  referencing neither) -- point compat constants at the real ones.

## pg-java-core

### High

- [x] **C1.** Decompose `CoreConnection` (see T1). Includes C2 as a sub-step.
  *(Partially done: `QueryTimeoutController` (arming, cancel/disarm race, stuck-cancel
  escalation, the JDBC override, the test seams) and `BackgroundListener` (the
  LISTEN/NOTIFY reader thread and its state) are now collaborators; the batch path is
  restructured per C2. Deliberately NOT extracted: the statement cache + transaction
  control -- both are welded to the connection's private busy/transaction state, and
  pulling them out would mean widening that state to the whole package; revisit
  alongside the ADR-0020/N7.3 internal-package work where the package boundary changes
  anyway.)*
- [x] **C2.** `executeBatch` (:684-818) is ~135 lines/4 nesting levels -- split into
  `resolveFirstRun` / `streamWindow` / `handleWindowResult`.
  *(Done as a private inner `BatchExecution` per call: `run()` / `runOne()` /
  `fillWindow()` over per-call fields -- inner so no connection state visibility widens.)*
- [x] **C3.** Delete the dead eager-encode path in `ParameterEncoder` (`encode(...)`
  overloads, `Encoded`, `EMPTY`, byte[][] materialization, :55-59/:169-196). Verified:
  only `ParameterEncoderTest` calls it -- remove path + its test coverage.
  *(Done: the test's OID/value assertions were preserved by re-expressing its helper
  over `encodeDeferred`, materializing values from the Bind wire form.)*
- [ ] **C4.** Narrow/segregate the `CoreConnection` public surface (see T4 / ADR-0020).
- [x] **C5.** Centralize big-endian int16/32/64 helpers duplicated in
  `AbstractCodec:74-114`, `SimpleRow:328-375`, `LargeObjects`. *(Done:
  `protocol.buffer.BinaryNumbers`; AbstractCodec's protected codec-author helpers keep
  their signatures and delegate.)*

### Medium

- [x] **C6.** `fromString` boilerplate repeated across ~11 config enums (`SslMode`,
  `Autosave`, `QueryMode`, ...) -- one shared parse helper. *(Done: `ConfigValues.parse`
  / `parseWords`; each enum keeps only its token switch, error messages byte-identical.
  `RequireAuth` stays separate: it parses a method list, not a token.)*
- [x] **C7.** Result-stream duplication: `PullResultStream`, `PipelineResultStream`,
  `BufferedResultStream` re-implement the `currentRow()` guard (identical message,
  `PullResultStream:124` / `PipelineResultStream:88`), the transient-row gate, and the
  `checkValueLengths` loop (:195-213 vs :145-161) -- extract shared helpers. *(Done for
  the two genuinely identical pieces via `RowExposure`. `BufferedResultStream`'s
  currentRow deliberately has no guard (scrollable semantics), and the transient-row
  allocation gates differ structurally per stream, so both stay local.)*
- [x] **C8.** SQLSTATE magic strings (`"0A000"`, `"26000"`, `"25P02"`, `"57014"`) inlined
  in `CoreConnection:476,481,949` and `PgPipeline:850` -- `SqlStates` constants + an
  `isRetryablePreparedFailure` predicate. *(Done: `SqlStates` with
  `invalidatedPreparedStatement`; only 0A000/26000/22000 appeared as bare literals --
  25P02/57014 were mentioned in comments only.)*
- [ ] **C9.** `ParameterEncoder.resolve*` methods thread 7-8 parallel-array params --
  introduce a `Resolution` accumulator; also unify the near-identical `resolve(List)` /
  `resolve(Object[])` overloads (:75-107).
- [x] **C10.** `SessionCommands:33-73` uses legacy switch+break amid an arrow-switch
  codebase. *(Done: arrow switches; the deallocate/search_path arms became named
  helpers.)*

### Low

- [x] **C11.** ~21 inline fully-qualified names in `CoreConnection`
  (`java.util.concurrent.*`, `java.time.*`) -- import and shorten; also the
  `java.util.LinkedHashSet` field at :110. *(Done; the count had already shrunk as the
  timeout/listener extractions took their FQNs with them.)*
- [x] **C12.** Run-once close-hook pattern duplicated
  (`PullResultStream.completeAndRelease`, `PipelineResultStream.finish`, disarm
  plumbing) -- tiny idempotent-Runnable wrapper. *(Done: `OneShot`, with a shared no-op
  for the hook-absent case; the disarm actions themselves were already idempotent.)*
- [x] **C13.** `setSearchPath`/`setApplicationName` (:1239-1253) identical but for GUC
  name -- private `setConfig` helper. *(SQL text sent to the server is byte-identical.)*
- [x] **C14.** Copy-pasted `busy=false; disarm.run()` catch blocks in `execute` (:195),
  `executeUnnamed` (:432), `executePreparedInternal` (:639) -- `sendArmed` helper.
  *(The batch path keeps its own handling: it flips `busy` before the try and reports
  committed-prefix counts.)*
- [x] **C15.** `core.auth` naming: `-Authenticator` vs `-Authentication` vs `Auth-`
  prefixes (`Md5Authentication`/`ScramAuthentication` are mechanisms, not
  Authenticators) -- standardize and document the role split. *(Done: the package-private
  algorithm helpers are now `Md5Mechanism`/`ScramMechanism`; the role split
  (Authenticator strategy / AuthenticationProvider SPI / mechanisms) is documented in
  the package-info added under C19. The public `Authenticator`/`AuthExchange` names are
  Experimental API and stay.)*
- [x] **C16.** `PgPipeline.StatementKey` hand-writes equals/hashCode (record candidate);
  it and `CoreConnection.cacheKey` use two different key strategies for the same
  concept -- unify. *(Done: flattened string key matching the connection's shape; a
  record was no simpler since record equality is identity for arrays.)*
- [x] **C17.** `ConnectionStringParser.decodeHostPortPreservingBrackets` (:115-119) is a
  misnamed no-op wrapper -- inline or rename. *(Inlined.)*
- [x] **C18.** `PgConnections.sslAttempts` (:253-260) models TLS attempt order as
  `List<Boolean>` -- a small enum/record reads better. *(Done: the four valid orders are
  named static final immutable lists.)*
- [x] **C19.** Add `package-info.java` for `core.auth`/`core.codec`/`core.transport`.

## pg-java-jdbc (protocol module: clean, no material findings)

### High

- [x] **J1.** Shared SQL lexer + `SqlParser` single token cursor (see T2).
  *(Done: skip-based primitives in the non-exported `com.jackdb.pgjava.jdbc.sql.SqlLexing`,
  consumed by both `SqlParser` (copying verbatim from the returned indexes) and
  `InsertShape.tokenize` (declining on the -1 unterminated sentinel). `SqlParser`'s five
  walkers now share the primitives and lost their throwaway StringBuilder sinks.
  `InsertShape` also picked up the correct non-ASCII dollar-tag classes and `E'...'`
  backslash handling from the shared code -- both changes can only turn a decline into a
  decline, so the recognizer's accept set is unchanged. Core's
  `ConnectionStringParser`/`ScalarCodecs.CompositeText` quote-walking was deliberately
  left out: those parse connection-string and composite-literal quoting, which are
  different grammars in a lower module.)*
- [x] **J2.** Decompose `PgResultSet` (see T1). *(Done: temporal conversions (both
  plain and zone-aware forms, `parsePgDate`, the PG date formatter) moved to
  `JdbcTemporals`; the updatable-engine resolution (`resolve` + catalog column/PK
  lookup + `Updatability` holder) and DML execution moved to
  `UpdatableResultSetSupport`. Cursor/row state stays in `PgResultSet`
  (1914 -> 1683 lines). Refcursor opening left in place -- it is 20 lines wired to the
  statement context.)*
- [x] **J3.** Table-OID->name query byte-identical in `PgResultSet.lookupTableName`
  (:1316) and `PgResultSetMetaData.lookupTable` (:180) -- one helper. (Verified.)
  *(Done: shared `CatalogLookups.tableName`.)*

### Medium

- [x] **J4.** Boolean parsing (see T3) -- includes the `MaterializedRow` inconsistency.
  *(Done: core `PgBooleans.parseOrNull`; each site keeps its own error type/message, the
  JDBC coercion normalizes case first so its accept set is unchanged, and
  `MaterializedRow.getBoolean` now matches `SimpleRow` -- a deliberate behavior fix
  ("t" was silently false via `Boolean.valueOf`), covered by a regression test.
  `ConnectionStringParser.isTruthy` stays separate: it is a libpq-style truthy check
  with different semantics (empty means true, never throws).)*
- [x] **J5.** `SimpleRow` vs `MaterializedRow` re-code numeric range-checked conversions
  (`intExact`/`longExact`, MaterializedRow :284-304) -- shared helper.
  *(Reviewed, declined: the two rows convert different value models -- SimpleRow parses
  wire text/binary bytes via the AsciiNumbers/BinaryNumbers fast paths, MaterializedRow
  narrows already-decoded Number objects. Only the error-message shape is shared;
  extracting the single-user Number narrowing would add indirection, not remove
  duplication.)*
- [x] **J6.** `zoneOf(Calendar)` copied verbatim (`PgResultSet:686`,
  `PgPreparedStatement:377`). *(Done: `JdbcTemporals.zoneOf`, seeding the J2 helper.)*
- [x] **J7.** `PgDriver` lists the four JDBC-only property keys twice, incl. 4-deep
  nested `stripQueryParam(...)` (:384-405) -- one `JDBC_ONLY_KEYS` set, loop it.
  *(Done: `JDBC_ONLY_PROPERTIES`.)*
- [x] **J8.** `BatchArrayExecution`/`BatchMultiValuesExecution` live in `jdbc` while all
  collaborators (`InsertShape`, `ValuesTemplate`, `RewriteResult`, `CountSemantics`)
  live in `jdbc.batch` -- move them into `batch`. *(Tests moved with them; whether
  jdbc.batch stays an exported package is an N7.3 surface decision.)*
- [x] **J9.** Exception-helper naming triad: `PgSqlExceptions` (mapper),
  `SqlExceptionFactory` (SPI), `PgExceptionFactories` (single-slot registry) -- rename
  for role clarity. *(Done: the registry is now `SqlExceptionFactoryRegistry`; the
  mapper and SPI names already state their roles and stay.)*
- [x] **J10.** `SqlParser` is public with zero consumers outside jdbc (verified) --
  package-private.
- [x] **J11.** `PgConnection` telescoping constructors (:67-95, only the 4-arg used) --
  collapse.

### Low

- [x] **J12.** `PgStatement.consume` -- extract the materialize predicate (:172-175) into
  a named `shouldMaterialize()`.
- [x] **J13.** `PgResultSet` temporal conversions exist as zoned/non-zoned near-duplicate
  pairs (:563-623 vs :692-742) -- consolidate carefully (semantics differ for tz types).
  *(Reviewed, kept separate (now both in `JdbcTemporals`): the no-zone forms implement
  java.sql valueOf semantics, the zoned forms explicit-instant math; folding them through
  `ZoneId.systemDefault()` risks DST-gap edge behavior for zero observable win.)*
- [x] **J14.** `SqlParser.parse:42` allocates `int[2]` with an explicitly unused slot.
- [x] **J15.** `PgDatabaseMetaData` inlines large column-name array literals per method.
  *(Reviewed, declined per the review's own note: each shape is method-specific, so named
  constants would only move the literals away from their one use site.)*
- [x] **J16.** `PgStatement` holds both `queryTimeoutSeconds` and a `Duration` -- derive
  one from the other.
- [x] **J17.** `PgCallableStatement.outColumn` linear-scans a `TreeSet` per accessor
  (~40 call sites) -- precompute an index map.

## pg-java-pgjdbc-compat (+ bench)

### High

- [x] **P1.** `catch (PgException e) { throw PSQLException.from(e); }` hand-written ~25x
  across `LargeObject` (9x), `LargeObjectManager`, `CopyManager`, `CopyInImpl`,
  `CopyOutImpl`, `PgConnectionImpl` -- one `PSQLExceptions.call/run(throwing lambda)`
  helper. *(Done for the 15 pure-translation sites via the non-exported
  `org.postgresql.internal.PSQLExceptions`; the `CopyInImpl`/`CopyOutImpl` catches also
  flip their `active` flag and deliberately keep explicit catches.)*
- [x] **P2.** Single-source `PGProperty` / `PgPropertyMappings` (see T5a -- already
  diverging). *(Done: `PGProperty` owns the pgjdbc-visible metadata (defaults and
  descriptions); the mappings table keeps only support/coreName/valueMapper and derives
  the rest from the catalog -- a mapping without a catalog entry now fails at class load,
  and a test asserts the derivation. Only the `applicationName` alias and the pg-java
  native `rewriteBatchUsingArrays` carry local metadata. Side effect: where the tables
  disagreed, `Driver.getPropertyInfo` now reports the pgjdbc-documented default (e.g.
  `connectTimeout` "10" instead of blank) -- a parity fix, not a regression.)*
- [ ] **P3.** URL query-string parsing + percent-coding duplicated 3x with two different
  encoders (`Driver.translateUrl/rawProperty/decode/encode` :315-410 hand-rolled vs
  `BaseDataSource` :143-225,:538-544 using `URLEncoder`) -- one internal `PgUrl` helper;
  pairs with slimming `Driver` (449 lines) down to SPI + registration.
- [x] **P4.** `prepareThreshold` "negative => 1" rule reimplemented in 4 places
  (`Driver:206`, `PgConnectionImpl:166`, `PgStatements:73`, `PgPropertyMappings:120`) --
  centralize; fold in the magic default `5` appearing in 3 places.
  *(Done: `VendorSettings.normalizePrepareThreshold` + `DEFAULT_PREPARE_THRESHOLD`.)*

### Medium

- [x] **P5.** Dynamic-proxy handler boilerplate (unwrap/isWrapperFor/hashCode/equals/
  toString + reflective-invoke unwrapping) copy-pasted between `PgConnections:51-100`
  and `PgStatements:60-113` -- shared base handler. *(Done: static `CompatProxies`
  helpers rather than a base class -- each handler keeps its own routing.)*
- [x] **P6.** `configureNative()` identical in `PGConnectionPoolDataSource:48-56` and
  `PGXADataSource:33-41` -- shared helper on `BaseDataSource`.
  *(Done: `copyIdentityTo` taking setter refs; the natives share no base type.)*
- [x] **P7.** Geometric text helpers hang off `PGpoint` (:64-99) but serve 6 sibling
  types, and the point-list render loop is duplicated in `PGpath`/`PGpolygon` --
  package-private `GeometryText` util.
- [x] **P8.** Dead code: unused `PgConnections.wrap(Connection)` (:26) and
  `PgConnectionImpl(Connection)` (:39) single-arg overloads -- delete.
  *(Done for `PgConnectionImpl(Connection)`; `PgConnections.wrap(Connection)` turned out
  to be exercised heavily by the compat unit tests and stays as their entry point.)*
- [x] **P9.** `Driver.Translated` wraps a single field (:226) -- return the map directly.
- [ ] **P10.** `BaseDataSource` getters inconsistently apply defaults (some via
  `bagProperty`, some raw `properties.getProperty`) -- route all through the
  default-aware path.
- [x] **P11.** Compat `org.postgresql.core.Oid` hard-codes ~90 literals (see T5b).
  *(Done in two steps: first the 57 constants core already named were re-pointed at
  `core.Oids` (verified equal first); then the missing types (geometric, text-search,
  record, void, remaining array forms) were added to `protocol.Oids` + `core.Oids` so
  every compat constant now references the catalog -- only the `REF_CURSOR` aliases are
  local. `OidTest` reflectively guards all 80.)*
- [ ] **P12.** bench: `PgApi` handles repeat the reflective-invoke translation 3x;
  `PipelineHandle` has 14 `Method` fields + 14-arg constructor; `BenchCommand.call()`
  is ~200 lines -- extract helpers.

### Low

- [x] **P13.** `PgPropertyMappings.Mapping` is an immutable 6-field carrier -- make it a
  record; convert its legacy colon-switch value translators to arrow form.
- [x] **P14.** `CopyInImpl:42-47` instantiates a functional interface anonymously --
  lambda.
- [x] **P15.** `PGSimpleDataSource:24-32` `getConnection` overrides only call super --
  remove.
- [x] **P16.** Geometric subclasses redeclare `implements Serializable, Cloneable`
  already on `PGobject` -- drop the noise. (Keep `point` vs `points` field names:
  pgjdbc compat.)
- [x] **P17.** `PGProperty` typed accessors call its own `@Deprecated get(...)` -- use
  `getOrDefault`.
- [x] **P18.** Internal helpers `PgConnections`/`PgStatements`/`PgConnectionImpl` sit
  package-private inside the public `org.postgresql` package with names colliding with
  core/jdbc types -- consider clearly-internal names (e.g. `CompatConnectionProxy`).
  *(Done: `CompatConnections` / `CompatStatements` / `CompatConnectionView`.)*

## Intentional -- reviewed and deliberately not tasks

- `PgExceptionFactories` global mutable static: documented single-installer seam for the
  compat driver.
- `MaterializedResultStream` vs `BufferedResultStream` split: documented
  performance/fidelity decision, not accidental duplication.
- Mass `notUpdatable()`/`namedNotSupported()` overrides in `PgResultSet`/
  `PgCallableStatement`: unavoidable JDBC interface surface.
- `core.Oids` mirroring `protocol.Oids` is deliberate, compile-checked layering (N4.4);
  only the compat `Oid` copy (P11) is drift-prone.
- Compat `AutoSave`/`PreferQueryMode` spellings diverge from core `Autosave`/`QueryMode`
  because pgjdbc's public API dictates them.
- Six empty-message singleton records in `protocol/message` repeat `INSTANCE`+`decode()`
  boilerplate -- sealed-type exhaustiveness rules out merging; accepted.

## Suggested sequencing

1. **Small, safe, high-confidence extractions** (1 PR each, mechanical):
   P1, J3, J6, J7, P8, P9, P15, C13, C14, J14 -- pure de-dup/dead-code, trivially
   reviewable.
2. **Drift-risk single-sourcing**: P2 (property catalogs), T3/J4 (booleans), P4
   (threshold rule), C8 (SqlStates), P11 (Oid).
3. **Shared lexer** (T2/J1) -- enables the `SqlParser` internal cleanup and de-risks
   future SQL-scanning fixes (the recent non-ASCII dollar-quote fix touched exactly
   this code).
4. **God-class decomposition** (T1: C1/C2, J2) -- largest churn; do after 1-3 shrink
   them.
5. **API surface / ADR-0020** (T4: C4, J10, interface extraction) -- schedule as/with
   N7.3.
6. Opportunistic Low items bundled with nearby edits.

Every item is intended to be no-functional-change: unit tests (`mvn test`) must stay
green per module, and refactors touching `CoreConnection`/`PgResultSet`/`SqlParser`
should also run the Docker-gated IT profile before merge.
