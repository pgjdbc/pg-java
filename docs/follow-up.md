# Follow-ups deferred by the milestone loop

## CancellationTimeoutIT is load-sensitive (2026-07-26)

`clientQueryTimeoutCancelsQueryBlockedInPrime` failed once on the postgres:15
leg of a full 9.1-18 matrix run -- `expected: <57014> but was: <null>`, i.e. the
`PgException` it caught carried no SQLSTATE, so the query failed for a reason
other than the server cancelling it. It then passed twice in isolation on the
same image, and 14 and 16 passed in the same sweep, so this is timing, not a
version-specific bug and not a regression from the ADR-0020 work landing
alongside it.

Not root-caused. The test arms a 500 ms client `queryTimeout` against
`SELECT pg_sleep(30)` and expects the out-of-band cancel to come back as 57014.
Under load (the matrix runs fifteen Maven builds and containers back to back)
the plausible failure is the timer firing before the query is actually on the
wire and in flight, so `cancel()` sees a not-yet-busy connection and skips --
`CoreConnection.cancel` deliberately no-ops when `!busy` -- and the query then
dies some other way. That is a guess, not a diagnosis.

Worth doing properly, because it will flake in CI the same way and a
cancellation test that cries wolf is worse than none: reproduce it under
artificial load, and either make the assertion wait for the query to be
observably in flight or widen it to accept the honest set of outcomes. Related:
`docs/follow-up.md`'s N2.7 entry already wants a mock-server harness for the
adversarial cancellation interleavings, which is where a deterministic version
of this belongs.
Files: `postgresql-client/src/test/java/org/postgresql/client/core/it/CancellationTimeoutIT.java`,
`postgresql-client/src/main/java/org/postgresql/client/core/QueryTimeoutController.java`,
`CoreConnection.cancel`.

## pgjdbc NotifyTest's async cases are flaky in our runs (2026-07-27)

`jdbc2/NotifyTest`'s async family fails intermittently, and it is the class rather
than any one method. Four consecutive runs of identical code, during a cleanup
round that changed no behavior:

| run | outcome |
| --- | --- |
| 1 | `asyncNotifyWithEndlessTimeoutAndMessagesAvailableWhenStartingListening` failed |
| 2 | clean, gate PASS |
| 3 | `asyncNotify` failed |
| 4 | clean, gate PASS |

Both failures were `expected: <1> but was: <2>` -- one notification too many --
and neither method is in the baseline. Three of the four *other* async cases in
the class are permanent baseline failures, so the family is already known-bad;
these two are the ones that flip.

The plausible cause is a leak between methods rather than a driver bug: several
of them LISTEN on the same channel name (`mynotification`), so a notification
delivered late from a sibling arrives as an extra one here. That is a guess. What
is measured is that the failing method varies run to run while the code does not.

Worth pinning down because it has already cost two false regression signals: the
gate failed twice on a change set with no behavioral content, and only a re-run
distinguished it. If it recurs, the question is whether the driver delivered two
notifications or the test collected one from a previous method -- our own
`NotificationListenerTest` and the LISTEN/NOTIFY ITs cover the driver side and are
stable across every run.

## Statement.setMaxRows is enforced client-side only (2026-07-25)

Every path caps rows in the client and lets the server produce and transmit the
rest: `BufferedResultStream.drain(live, connection, maxRows)` and
`MaterializedResultStream.drain(live, maxRows)` stop collecting at the cap and
then `live.close()`, which drains and discards the remainder off the socket; the
streaming path does the same in `PgResultSet.next` (the `maxRows` guard calls
`drainStream()`). No core API accepts a row cap -- `CoreConnection.execute`
takes only `fetchSize`, which becomes `Execute("", fetchSize)`.

`SELECT * FROM big_table` with `setMaxRows(10)` therefore transfers the whole
table. JDBC permits this ("any excess rows are silently dropped"), so it is not
a correctness bug, but pgjdbc pushes the limit into the protocol and we are
strictly worse on a case applications do hit. The bench never sets maxRows, so
nothing measures it.

A fix rides the bounded-Execute machinery that already exists: pass a row cap
into the core execute, use `min(fetchSize, remaining)` for the Execute row
count, and stop resuming once the cap is reached (closing the portal). The
wrinkle is the fetchSize-0 path, which currently sends `Execute.UNNAMED_UNLIMITED`
and would need a bounded Execute plus the `PortalSuspended` handling it does not
have today. MockServer-verifiable.
Files: `postgresql-client/.../CoreConnection.java` (`execute`, `executeUnnamed`,
`executePreparedInternal`), `ExtendedQueryResultStream.java` (`onPortalSuspended`),
`BufferedResultStream.java` (`drain`), `postgresql-client-jdbc/.../PgStatement.java`
(`consume`), `PgResultSet.java` (`next`).

## Runtime dependency footprint vs pgjdbc (2026-07-25)

The core driver has five compile-scope runtime dependencies: `scram-client`,
`scram-common`, `saslprep`, `stringprep`, and `slf4j-api`, all non-optional
(`module-info` says `requires org.slf4j`, not `requires static`). pgjdbc
42.7.13 has **zero**: it shades ongres SCRAM into `org/postgresql/shaded/...`
(verify with `jar tf` on the artifact) and logs through `java.util.logging`.

`docs/dependencies.md` vets our licences properly but does not record that the
driver we benchmark against solved this, so nothing in the docs flags it as a
competitive gap. It is real: "drop this jar in" versus "reconcile four
transitive artifacts, and add slf4j-api or fail at class-load" is an adoption
difference, and it matters more for a driver than for most libraries because
drivers get dropped into containers, agents, and shaded uber-jars.

Options, in rough order of cost: make SLF4J optional (`requires static
org.slf4j` plus a no-op fallback, or an internal logging facade); shade the
ongres tree the way pgjdbc does (relocated, with the licence files carried);
or implement SCRAM-SHA-256 in-house against RFC 5802/7677 -- which pgjdbc chose
not to do, preferring to shade. Any of these is a structural decision and wants
an ADR, not a silent change. Interacts with N7.1 (release engineering) and the
GraalVM metadata in `postgresql-client-native-smoke`.

## Hibernate suite: a reused checkout can serve stale bundles (2026-07-27)

`run.sh` reuses `target/hibernate-suite/hibernate-orm` across runs. The tests
that load a packaged PAR read a *generated* bundle
(`hibernate-core/target/bundles/<par>/*.properties`), which Gradle does not
regenerate when only a `-D` changes: after a run against a different endpoint,
`PackagedEntityManagerTest.testOverriddenPar` connects to the old host:port and
fails with `AssertionError: JdbcEnvironment was not found` (the real
SQLException is swallowed -- Hibernate cannot build the converter that early).

Seen when the endpoint changed between two runs of the same checkout. `rm -rf
hibernate-core/target/bundles` before the run fixes it; the class then passes
14/14. Worth making step 5 delete the bundle output, or gate the reuse on the
endpoint being unchanged.
Files: `compat-suites/hibernate/run.sh` (step 2 checkout reuse, step 5 test run).

## Single-character prepared-statement names (2026-07-25)

`CoreConnection` names prepared statements `pgjava_s<N>` and batch statements
`pgjava_b<N>` (`generateStatementName`, `beginBatch`). The package migration
(ADR-0022) deliberately left these alone, so they are now the last place the old
project name appears in shipped behaviour.

Shorten them to single characters (pgjdbc uses `S_1`/`C_1`): the name rides every
`Parse` on the wire, so the bytes are not free, and a shorter prefix costs
nothing in readability. Two constraints: the names are server-observable in
`pg_prepared_statements` and server logs, so operators may be matching on them,
and they must stay distinct enough to tell our statements apart from another
driver's on a shared server. Needs an integration sweep, not just unit tests.
Files: `postgresql-client/src/main/java/org/postgresql/client/core/CoreConnection.java`.

## Compat isUseServerPrepare -- faithful server-prepared state (2026-07-22)

The compat `PGStatement.isUseServerPrepare` shim answers `prepareThreshold != 0`
(a static approximation), so it reads true after a single execution with the
default threshold of 5 (pgjdbc-suite `BatchExecuteTest.testNoServerPrepareOneRow`).
A faithful answer needs plumbing: the core would expose whether a statement's
SQL is currently promoted to a named prepared statement (a
`PreparedStatementCache` lookup that must not perturb LRU order), the JDBC
`PgPreparedStatement` would surface it, and the compat statement proxy would
consult it. pgjdbc's semantics also count a multi-row batch as promoting
(their `testServerPrepareMultipleRows` expects true after a 3-row batch under
threshold 5), so the exposed state must reflect batch execution too, not just
the per-execute counter.

Items the permission-constrained local loop could not complete with a small, safe,
locally-verifiable change (no Docker, unit tests only). Each is deferred to the noted
milestone -- mostly N3.6 (integration tests against a live PostgreSQL), where the
server-observable behaviour can actually be verified.

## N5.7 -- statement-held parameter arrays are unsafe as specified (2026-07-28)

The plan's first open N5.7 item reads "statement-held parameter arrays / per-execute churn in
`ParameterEncoder` (`new Object[count]` per execute, two sites)". Pooling those arrays on the
statement (or the connection) **would corrupt the batch path**, and this is structural, not a
tuning question.

`CoreConnection.executeMultiStatementBatch` resolves every chunk up front, while the connection is
still idle, into `ParameterEncoder.Deferred[] resolved` -- deliberately, so a composite-resolution
error surfaces before any send. Each `Deferred` holds its own `typeOids`, `slots` and `codecs`
through a `WriteThroughValues`, and none of them is consumed until the Binds are appended further
down. So every chunk's arrays are live at the same time; a shared scratch would leave every chunk
holding the last chunk's values, and the failure would be silent wrong data, not an exception.
The same holds anywhere a `Deferred` outlives its resolve call.

A pool would therefore have to be scoped to the single-execute `List` overload only, and proven
not to reach `CorePipeline.appendStatement` (which also uses that overload -- whether it consumes
the `Deferred` eagerly at append time was not established).

**Measured cost, so the prize is known:** per-execute resolution allocates roughly

| parameters | B/op |
| --- | --: |
| none | 0 (the `DEFERRED_EMPTY` singleton) |
| 1 int | 176 |
| 3 ints | ~272 |
| 10 ints | ~650-700 |
| 3 strings | ~200-224 |

which is 3-4 small arrays plus the records. Worth something, but the same order as a single
`numericText` encode (144 B/op), against a call that also does a network round trip.

**There is no trustworthy KPI for this path**, which is the blocker to act on first. The committed
bytes/op reference (`docs/benchmarks/micro-bytes-per-op-001.md`) covers codecs and framing, not
bind resolution, and `ParameterEncoder` is package-private so `postgresql-client-bench-jmh` cannot
reach it. Measuring by hand with `getThreadAllocatedBytes` is not equivalent: the numbers above
moved 24-56 B/op between runs of *identical* code, because escape analysis eliminates the
short-lived records on some compilations and not others. Two ways to fix it, both with a cost worth
weighing before picking:

- put a benchmark class in package `org.postgresql.client.core` inside the bench module -- it works
  (bench-jmh has no `module-info` and shades to a classpath jar) but creates a split package;
- give the bench module core's test-jar and drive a real `CoreConnection` over `MockServer` -- no
  split package, but a build-only module gains a test-jar dependency.

Files: `postgresql-client/.../ParameterEncoder.java` (`resolve` overloads),
`CoreConnection.java` (`executeMultiStatementBatch` :937, `encodeDeferred` :316/:327),
`CorePipeline.java` (`appendStatement` :155).

## N3.6 -- JDBC integration suite (expansion)

The harness and an initial suite landed (`AbstractJdbcPostgresIT` + `DriverConnectIT`,
`ResultSetQueryIT`, `GeneratedKeysIT`). Remaining ITs to broaden coverage:

- **PgBouncer-JDBC pass** -- mirror the core `AbstractPgBouncerIT` (private Docker network +
  `edoburu/pgbouncer` in transaction-pooling mode) for a `java.sql.Connection`, and assert a
  simple CRUD + transaction works through the pooler.
- **Scrollable/updatable ResultSet IT** -- `TYPE_SCROLL_INSENSITIVE`/`CONCUR_UPDATABLE`
  navigation and `updateRow`/`insertRow`/`deleteRow` over live rows.
- **DatabaseMetaData IT** -- `getTables`/`getColumns`/`getPrimaryKeys`/`getTypeInfo` against
  real catalogs (validates N3.3, which is unit-tested only).
- The server-executing conformance assertions from N3.5, and the N3.4 items (CALL/INOUT,
  multiple result sets) once their code lands.

## box[] still encodes with a comma (2026-07-27)

The array *parser* takes a delimiter now; the *encoder* still writes a comma
unconditionally, so binding a `List<PGbox>` would produce a literal the server
rejects. That is why `CompatTypes` registers array codecs for every geometric
type except box, and why pgjdbc's `testCreateArrayWithNonStandardDelimiter`
stays red.

The encoder is `ArrayCodecs.ArrayCodec.encodeAsText`/`encodeTextTo`. The
delimiter belongs on the codec rather than being passed per call, since an array
codec is built for one array type and that type's delimiter never changes; the
registration sites in `ArrayCodecs.register` and `UserTypeCodecs.arrayCodec` are
where it would be supplied.
Files: `postgresql-client/src/main/java/org/postgresql/client/core/codec/ArrayCodecs.java`,
`postgresql-client-pgjdbc-compat/src/main/java/org/postgresql/client/compat/internal/CompatTypes.java`.

## Blob/Clob: the remaining pgjdbc BlobTest cases (2026-07-27)

`Blob`/`Clob` over an `oid` column are large-object-backed now, which closed
`Jdbc3BlobTest` entirely and most of `BlobTest`. The rest are three separate
things, none of them the Blob mapping:

- `setBlob(i, (Blob) null)` and an in-memory `Blob` bound to an `oid` column send
  a bytea, which the column rejects. A null Blob should bind as an `oid` NULL,
  and `createBlob()` should create a real large object (pgjdbc's does) so that
  what it returns can be stored in the column it came from.
- `setBlob(i, InputStream)` and the length-parameterized cases fail on
  "parameter length -1 is out of the supported range": the unbounded-length
  overload passes -1 through instead of reading to the end.
- `largeObjectRead1`, `skipPastEnd`, `skipPastMax`, `markResetWithInitialOffset`
  are about `org.postgresql.largeobject.LargeObject`'s own `InputStream`
  (mark/reset, skip past the end, a size limit), which is the compat layer's
  stream wrapper rather than the JDBC Blob.

## ResultSetTest's column-mapping cache tests are bucket A (2026-07-27)

Three of pgjdbc's `jdbc2/ResultSetTest` methods -- `testStatementResultSetColumnMappingCache`,
`testPreparedStatementResultSetColumnMappingCache` and the named-statement variant,
6 testcases between them -- assert on a **private field of pgjdbc's PgResultSet**,
read reflectively by name:

```java
Field f = rs.getClass().getDeclaredField("columnNameIndexMap");
```

They check that the label-to-index map is null until the first lookup by name and
cached afterwards. We do exactly that optimization (`SimpleRowMetadata`'s
`exactNameIndex`/`lowerNameIndex`, built lazily in `indexOf`), but under our own
names and on the metadata rather than the result set. Satisfying the test would
mean adding a differently-named private field to a different class purely so a
reflective lookup finds it.

They belong in `compat-suites/pgjdbc/EXCLUDED-CLASSES.md` bucket A alongside the
other white-box tests. They are not counted as a parity gap; fold them in at the
next recount rather than chasing them.

## PGBinaryObject is declared but not honored (2026-07-26)

`org.postgresql.util.PGBinaryObject` exists on the compat surface so ported code
that implements it compiles, but nothing calls it: a `PGobject` subclass that
implements it is still sent and read through its text form
(`getValue()`/`setValue(String)`).

That is a missed optimization rather than a wrong value, and only for a type
whose text and binary forms are both valid -- which is every type that worked
under pgjdbc's text query mode. A type that implements *only* the binary methods
and leaves `getValue()` unusable would break, and would have broken under pgjdbc
in text mode too.

Honoring it means a codec that binds `lengthInBytes()`/`toBytes()` on the write
side and `setByteValue()` on the read side, registered for the type's OID the way
`PGobjectCodec` already registers the text form. `PGobjectRegistry` is where the
per-OID mapping lives, so the natural shape is a binary-capable variant selected
when the registered class implements `PGBinaryObject`. Until then the workaround
is to register a core `Codec` directly on the connection.

pgjdbc's `CustomTypeWithBinaryTransferTest` covers this, and also calls
`QueryExecutor.removeBinarySendOid`, which the compat layer refuses; both need
answering before that file passes.
Files: `postgresql-client-pgjdbc-compat/src/main/java/org/postgresql/util/PGBinaryObject.java`,
`.../client/compat/internal/PGobjectCodec.java`, `.../PGobjectRegistry.java`.

## N1.9 -- NullAway beyond core: the jdbc and compat modules (2026-07-26)

NullAway is at ERROR and clean over `org.postgresql.client.protocol` and all of
`org.postgresql.client.core`. `-Xlint:all` is gated with `-Werror`. What remains is
`postgresql-client-jdbc` and `postgresql-client-pgjdbc-compat`, neither of which has been
measured; add each package to `AnnotatedPackages` in the root POM to find out.

**Read this before starting: a scripted pass on the core package was tried and backed
out, and the same trap is waiting in the jdbc module.** Annotating by script -- derive the
fix from the message, re-run, repeat -- does not converge and should not be trusted:

- **It cascades outward faster than it closes.** Annotating a return makes every call site
  passing that result a new "passing @Nullable where @NonNull is required". Over four
  rounds the count went 146 -> 151 -> 131 -> 129 while the dominant category *grew* from
  34 to 78. The mechanical categories (returns, fields, initializers) drain; the ones
  needing judgement accumulate.
- **It produces wrong annotations.** `CoreConnection.codecContext()` was marked
  `@Nullable` because it returned a nullable field, but it never returns null -- it yields
  `CodecContext.defaults()` or the value assigned immediately above. The correct fix was
  restructuring to return a local. A script cannot tell those apart, and on a Stable type
  a wrong `@Nullable` is a published contract that is false.

The core package was then done one file (or one closely-related group) per commit, reading
the code, which converged: 146 -> 0 with the count never rebounding after a commit. Expect
roughly a third of each file to be a genuine decision rather than a transcription.
`CoreConnection` bore that out: of 36 findings the split was roughly half
genuinely-optional values, a third invariants that needed stating as explicit assertions
rather than annotations, and two that were not nullable at all.

Two real defects came out of the core pass, both of which had been reachable:
`TypeCache` registered a domain codec built on a possibly-null base type, and the
`lo_*` fastpath decoders folded an absent result into a length-check message that named
the wrong problem.

The jdbc module will differ in one way worth planning for: `java.sql` is unannotated, so
every override of a JDBC method inherits an unannotated signature and NullAway will not
push nullability across that boundary. The findings will concentrate in the driver's own
fields and helpers rather than in the API surface, and `ResultSet` getters (which return
null for SQL NULL by contract) are the obvious first cluster.

The other tools left over from N1.9 are each one commit, so they are plan items rather
than follow-ups: forbidden-apis (N1.23), Error Prone's own checks (N1.24), and SpotBugs
scoped to protocol/codec (N1.25). `docs/static-analysis.md` carries the reasoning and the
scope agreed for each.

Raising the JaCoCo floor above 20% stays here, because it is a judgement call rather than
a task: `postgresql-client-jdbc` at ~27% line is the binding constraint, so any increase
is really a decision about how much JDBC-layer testing to fund.

## N2.7 -- cancellation-race malicious/adversarial case

The oversized-frame and SCRAM channel-binding downgrade clauses of N2.7 are covered by pure-unit
tests (`FrameReaderTest`, `ProtocolDecoderTest`, `FuzzDecodeTest`, `ScramAuthenticationDowngradeTest`).
The remaining clause -- cancellation-race cases -- cannot be exercised as a pure-unit test: it needs
a scripted/mock server (or a live one under concurrency) that drives an out-of-band `CancelRequest`
against an in-flight query and interleaves the `ErrorResponse (57014)` with in-flight `DataRow`
frames, asserting the driver neither hangs nor mis-attributes the cancel to a later query. This
requires transport/concurrency wiring beyond the current unit harness. Existing related coverage:
`CancellationTimeoutIT` and the JDBC `QueryTimeoutIT` prove the happy-path cancel end-to-end against
a real server; the adversarial interleaving is the gap. Defer to a mock-server harness item.

## C12.2 -- prepared-statement cache residuals (0A000 in transactions, 26000 retry)

Two adjacent defects observed while fixing analysis-004 F6, both small but needing care:

- **0A000 retry inside an explicit transaction:** `executeCached`'s transparent re-prepare
  catches 0A000 and re-prepares, but inside an explicit transaction the transaction is already
  FAILED at that point, so the retry's Parse is rejected with 25P02 ("current transaction is
  aborted") -- the caller sees a confusing error instead of a transparent retry. Correct
  search_path keying (F6 fix) avoids the common trigger, but DDL can still cause it. A fix
  would detect the in-transaction case and rethrow the original 0A000 as-is (or document).
- **26000 retry -- DONE (N1.21):** a cached statement that disappears server-side for a reason
  the SessionCommands detector cannot see (e.g. a function running DISCARD) now retries once
  (drop from cache, re-prepare), mirroring the 0A000 path and pgjdbc behavior; like 0A000, the
  retry is skipped inside a FAILED transaction.

## N2.9 -- default TLS gate for cleartext/MD5 (and bearer-token) credentials

Deferred (analysis-004 F5): by default the driver still *sends* a cleartext password or MD5
digest when the server requests it over a non-TLS TCP channel. N2.9 deliberately deferred a
hard refusal because (a) N2.1 kept the libpq-parity `sslmode=prefer` default as a product
choice, (b) libpq and pgjdbc both send cleartext over plaintext unless configured otherwise,
and (c) PgBouncer/local-proxy deployments commonly rely on plaintext + password auth.

What exists today:

- **N2.12 disclosure WARN** -- `StandardAuthenticator` warns at the moment a password or MD5
  digest is about to cross a plaintext channel (before disclosure, regardless of sslmode;
  Unix sockets exempt).
- **N2.3 transport WARN** -- post-connect warning for unauthenticated transports.
- **Opt-in refusal** -- `require_auth=!password,!md5`, or any TLS-guaranteeing `sslmode`;
  a custom `AuthenticationProvider` can reject via `context.isTls()`.

**RESOLVED (2026-07-28, audit H-1):** refuse-by-default with an explicit opt-out. The driver
refuses `password`/`md5` over an unencrypted TCP channel before the credential is disclosed;
`allowUnencryptedPasswordAuth=true` restores the old behavior, and the pgjdbc compat layer
sets it so a jar swap does not change what an application does. See the ADR-0009 amendment.

## N4.3 -- vendor-extension ring functional ITs

The vendor-extension ring is implemented (value classes `PGobject`/geometric/`PGInterval`, plus the
`CopyManager`, `LargeObjectManager`, `PGSimpleDataSource`, and `PGConnection` wrapper shims). The
value classes are unit-tested; the connection-bound shims are compile- and constant-tested only,
because their real behaviour needs a live server. Deferred ITs (JDBC integration suite):

- **CopyManager round-trip** -- `copyIn(sql, InputStream)` and `copyOut(sql, OutputStream)` against a
  temp table via the compat `PGConnection.getCopyAPI()`, asserting the row counts (the core
  `PgCopyOutStream.handledRowCount()` accessor added here is exercised by the core `CopyIT` but the
  compat wrapper is not). Files: `org/postgresql/copy/*`.
- **LargeObjectManager round-trip** -- DONE: `LargeObjectManagerIT` (over the new
  `AbstractCompatPostgresIT` Testcontainers harness, which any later compat IT can reuse) runs
  `createLO`/`open`/`write`/`seek`/`read`/`size`/`size64`/`seek64`/`tell64`/`unlink`/`delete`
  inside a transaction via `PGConnection.getLargeObjectAPI()`, plus cross-transaction persistence
  and the open-after-unlink failure. The core-side round-trip is `LargeObjectsIT`.
- **PGConnection.getBackendPID / getNotifications** -- assert the PID matches `pg_backend_pid()` and
  that a `LISTEN`/`NOTIFY` round-trip surfaces through `getNotifications()`.
- **PGSimpleDataSource.getConnection** -- obtain and use a real connection from the compat data
  source (only its bean/wrapper surface is unit-tested).
- **Automatic getObject -> PGobject read path** -- currently unknown/custom types read back as text;
  wiring `getObject` to return a `PGobject` needs a compat `ResultSet` wrapper (or core support) and
  is best verified against a live server.
- **PGConnection prepare-threshold / default-fetch-size mutators** -- `escapeIdentifier` and
  `escapeLiteral` are wired (pure, unit-tested). `getPrepareThreshold`/`setPrepareThreshold` and
  `getDefaultFetchSize`/`setDefaultFetchSize` still throw: `CoreConnection.prepareThreshold` is
  `final` and, more importantly, gates whether the statement cache is even constructed
  (`cacheEnabled` requires `prepareThreshold > 0`), so a runtime setter is not a simple field write
  -- it needs a mutable knob plus a decision on pgjdbc's boundary semantics (threshold `<= 0`) and on
  whether toggling it can enable a cache that was constructed disabled. `defaultFetchSize` is a
  smaller mutable-field change but shares the "affects the live execute path" caveat. Deferred as a
  considered core change rather than an in-loop edit. `addDataType` rides the getObject->PGobject
  path above; `cancelQuery` needs the core cancel wired plus a live-server functional test.

## Binary result formats -- describe-before-bind for genuinely-unnamed statements

Already done at HEAD (pinned by `BindResultFormatTest`): the named/prepared path requests per-column
BINARY result formats (`CoreConnection` prepared execute -> `ResultFormatPolicy.forColumns`; stable
scalar codecs in `ScalarCodecs` prefer binary), and the prepare threshold is fully configurable
(default 5; `prepareThreshold=` connection-string / JDBC property; min 0), so a throughput app can set
`prepareThreshold=1` to promote-and-go-binary on the first repeat.

Deferred: making the *unnamed one-shot* extended path reach binary. That requires splitting
`executeUnnamed`'s single pipelined batch (Parse + Bind + Describe.portal + Execute) into a
Describe-first round trip -- send Parse + Describe.statement + Flush, read the `RowDescription` to learn
the column OIDs, then send a Bind whose result formats come from `ResultFormatPolicy.forColumns`, then
Execute. This trades one extra round trip for binary, so it must be gated by a policy/config knob (only
worthwhile for repeated large results). It is MockServer-verifiable but is a fast-path flow redesign,
not a minimal local change; track here. Interacts with the "more binary decoders" work (a wider set of
binary-preferring codecs widens the columns that benefit) and is orthogonal to `fetchSize` (result
formats are chosen once at Bind, unaffected by the bounded-Execute resume loop).

## Thread the session Charset through the protocol buffers (audit R10, 2026-07-28)

`postgresql-client-protocol` encodes and decodes every wire *string* as UTF-8,
independent of the session `client_encoding`: `PgWriteBuffer.writeCString(String)`
and `writeString(String)` on the way out (SQL text, identifiers, statement and
portal names, startup and SASL fields), `PgReadBuffer.readCString()` on the way in
(column names in `RowDescription`, `ParameterStatus`, error and notice fields,
`NOTIFY` channel and payload). Parameter *values* already follow the session
charset -- `ParameterEncoder` passes `CodecContext.encoding()` to
`PgWriteBuffer.writeString(String, Charset)`, and the codecs decode with it.

Harmless in practice: every `client_encoding` PostgreSQL supports agrees with
ASCII on the low 128 code points, and the driver forces `client_encoding=UTF8`
unless `forceSessionDefaults(false)` turns that off. ADR-0011's amendment records
the caveat and `SessionBootstrap.nonAsciiEncodingWarning` warns at connect time
when the negotiated encoding is not ASCII-compatible.

To remove the caveat rather than document it:

- `PgWriteBuffer`: a per-buffer `Charset` (the buffer is per connection and
  reused), defaulting to UTF-8, used by `writeCString(String)`/`writeString(String)`.
- `PgReadBuffer`: the same, threaded from `FrameReader` through `Frame`
  (`Frame.java:96` is the only construction site).
- `WireChannel`: set both from `SessionState.encoding()` after bootstrap and on
  every live `client_encoding` `ParameterStatus`.
- The hard part is the pre-bootstrap window: `StartupMessage` (user, database,
  options), the SASL exchange, and `CancelRequest` are all written before the
  session encoding is known. libpq sends the startup packet in the encoding it is
  about to ask for, so the driver would have to derive the charset from
  `config` (an explicit `client_encoding` parameter) and default to UTF-8.

Only worth doing if a non-ASCII-compatible `client_encoding` becomes a real
requirement; nothing in the supported set (ADR-0004) is one.

## Unix-socket timed reads poll instead of blocking (audit R2, 2026-07-28)

`UnixSocketTransport.timedRead` (`UnixSocketTransport.java:145`) implements the
armed read timeout by switching the channel to non-blocking and retrying with an
exponential park, capped at 10 ms. Two costs follow, and they pull against each
other:

- An idle connection with a timeout armed wakes ~100x/s. The background NOTIFY
  listener arms a 250 ms tick (`BackgroundListener.java:25,51`) purely so
  `stop()` is noticed without closing the socket, so an idle `LISTEN` connection
  over a unix socket polls continuously for as long as it listens.
- Every read that has a timeout armed can sit up to 10 ms on data that already
  arrived, because nothing wakes the poll early. That is a latency cost on
  ordinary queries under `socketTimeout`, not just an idle-CPU cost.

Raising or lowering the 10 ms cap only moves cost between the two. Fixing it
properly means blocking on readiness, and none of the ways to do that is a local
change:

1. **`Selector.select(millis)`.** Correct and immediate, but `select` is not one
   of the operations Loom unmounts, so the waiting virtual thread pins its
   carrier -- a permanently pinned carrier per listening connection. Directly
   against ADR-0001. Would need one shared platform selector thread unparking
   waiters, i.e. reimplementing the JDK's own poller.
2. **Reader thread plus a handoff queue.** Keep the channel blocking (blocking
   NIO reads *do* unmount a virtual thread and wake on data), run one reader
   virtual thread per connection, and have `read` take from a bounded queue with
   `poll(timeout)`, which parks rather than spins. Non-destructive by
   construction: a timed-out read leaves the bytes queued. Costs an extra
   virtual thread and one copy per read on this transport, and needs care around
   EOF, error propagation, backpressure and `close()`.
3. **A readiness hint on the transport SPI.** The transport cannot tell "a query
   reply is imminent, latency matters" from "an idle listener tick, nothing is
   expected"; the caller can. A hint would let the cap scale with the armed
   timeout for the listener case only. Cheapest of the three, but it widens the
   public `Transport` SPI for what is really a workaround.

Only the unix transport is affected: TCP uses a real `SO_TIMEOUT` and blocks
properly. Option 2 is the one worth costing out if unix-socket `LISTEN` becomes
a supported deployment shape.

## Make the protocol fakes reachable from the jdbc and compat tests (audit R19, 2026-07-28)

`MockServer`, `LoopbackPgServer`, `BackendWire` and `ScriptedTransport` live in
`postgresql-client`'s test sources, so no jdbc or compat test can drive a real
protocol sequence without Docker. ADR-0003 promises fast Docker-free feedback;
those two modules have none of it. This is not hypothetical: the OID 0 regression
fixed in `116cbce` broke every compat connection, passed `./mvnw verify` clean,
and was caught only by the 9.1 integration leg.

The audit suggests a test-jar. That runs into JPMS: surefire patches test classes
into the module under test, and the fakes sit in `org.postgresql.client.core.transport`,
a package the main jar already exports -- a test-jar would split it. The shape
that works:

1. New build-only module `postgresql-client-testkit` (never published, like
   `postgresql-client-bench` and `postgresql-client-coverage`), depending on
   `postgresql-client`. No `module-info`, so consumers see an automatic module.
2. Move the four fakes into `org.postgresql.client.testkit`. They only touch
   exported API (`Transport`, `Frame`, `FrameReader`, `PgReadBuffer`,
   `PgWriteBuffer`, `MessageType`, `ProtocolConstants`), so nothing has to open up.
3. Update the ~34 core test files that import them (mechanical).
4. Test-scope the new module from `postgresql-client`, `postgresql-client-jdbc`
   and `postgresql-client-pgjdbc-compat`, each with
   `--add-reads <patched module>=postgresql.client.testkit` on the surefire
   argLine -- the same mechanism the root pom already uses for `jdk.jfr`, and
   necessary because a patched module cannot `requires` what its `module-info`
   does not name.
5. Demonstration test first: a compat unit test that opens a connection through
   `LoopbackPgServer` and asserts `CompatTypes.install` completes. That is the
   test that would have caught `116cbce`.

Note which fake is useful where: `MockServer` is a `Transport`, so it needs core's
internal assembly (`WireChannel` + `StartupOrchestrator`) and stays a core-test
tool. `LoopbackPgServer` speaks TCP, so jdbc and compat can reach it through an
ordinary JDBC URL -- it is the one that actually unlocks those two modules.

## Strict decoding for protocol strings (audit "Low", 2026-07-28)

`PgReadBuffer.readCString()` decodes with `new String(..., UTF_8)`, which turns
malformed input into U+FFFD instead of failing. Values already fail loudly
(`CodecContext.decode`, N1.19); protocol strings do not.

Not done, because the two classes of string want different answers and the
audit's one-line framing hides that:

- **Identifiers must be exact.** A mangled column name silently breaks
  `findColumn`/`getColumnName`; a mangled `NOTIFY` channel silently misroutes.
  Failing is better than a name that looks right and is not.
- **Diagnostics must survive.** An `ErrorResponse` whose message bytes are
  malformed is still the only account of what went wrong. Throwing a decode
  error there replaces the server's error with our own and loses the original
  entirely -- strictly worse for the person reading the log.

So the shape is two methods, not one: strict for `RowDescription` column names,
`ParameterStatus` and `NotificationResponse` channels; lenient for the
`ErrorResponse`/`NoticeResponse` fields.

There is also an interaction with the ADR-0011 amendment (audit R10). Those
strings are decoded as UTF-8 whatever the session `client_encoding` is, so
strict decoding would turn a `forceSessionDefaults(false)` session with a
non-UTF-8 encoding and a non-ASCII column name from "mojibake" into "the query
fails". That is arguably correct, but it is a behavior change for a
configuration the driver now warns about at connect time, and it should land
with that warning rather than before it.

## cleanup-001 -- the five quality items still open (2026-07-28)

`docs/reviews/cleanup-001.md` is worked through (50 of 55 items done); these
remain, recorded here so the review stays a dated record. Quality-only, no
functional changes:

- **C4** Narrow/segregate the `CoreConnection` public surface (its T4 /
  ADR-0020; the N7.3 lockdown made the class package-private, the wide
  internal surface remains).
- **C9** `ParameterEncoder.resolve*` threads 7-8 parallel-array params --
  introduce a `Resolution` accumulator and unify the near-identical
  `resolve(List)` / `resolve(Object[])` overloads.
- **P3** compat URL query-string parsing + percent-coding duplicated 3x with
  two different encoders (`Driver` hand-rolled vs `BaseDataSource` via
  `URLEncoder`) -- one internal `PgUrl` helper; pairs with slimming `Driver`
  down to SPI + registration.
- **P10** compat `BaseDataSource` getters inconsistently apply defaults (some
  via `bagProperty`, some raw `properties.getProperty`) -- route all through
  the default-aware path.
- **P12** bench: `PgApi` handles repeat the reflective-invoke translation 3x,
  `PipelineHandle` has 14 `Method` fields + a 14-arg constructor, and
  `BenchCommand.call()` is ~200 lines -- extract helpers.

## Wire pg_service.conf resolution into the connect path (2026-07-28)

`PgServiceFile` (the `pg_service.conf` parser, C5.3) is implemented but nothing
consults it. Its sibling `PgPassFile` is now wired behind an explicit opt-in
(`passfile=<path>` / `usepassfile=true`, b6d2020); `service=<name>` needs the
same treatment but no policy decision, since a service lookup is opt-in by
construction (no service name, no file read). Core first
(`ConnectionStringParser` / the connect path), then the compat mapping --
`PgPropertyMappings` currently registers `service` as unsupported, and the
wrapper plan tracks that half as W-B4.

## Compat property-mapping inconsistencies (wrapper-plan reconciliation, 2026-07-28)

Reconciling `docs/plans/pgjdbc-wrapper.md`'s checkboxes against the code
surfaced two mapping-table inconsistencies in
`postgresql-client-pgjdbc-compat`'s `PgPropertyMappings`:

- **`logServerErrorDetail` is implemented but classified `unsupported`.** The
  behavior ships (`ServerErrorRedaction`, wired via `Driver.vendorSettings()`
  and consulted in `CompatStatements`), yet the mapping entry still emits a
  misleading "not supported" WARN on every use. **RESOLVED (2026-10-23):**
  reclassified as emulated (6cebef72) -- not mapped, since forwarding it would
  send it to the server as a startup parameter.
- **`sslcrl` is warn-dropped though core accepts it.** Core's
  `ConnectionStringParser` and `SslMaterials` handle a CRL file, but
  `PgPropertyMappings` has no entry, so the property falls into the
  unknown-property warn+drop path instead of mapping through.
