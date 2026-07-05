# pg-java technical due-diligence audit

Date: 2026-07-05. Auditor basis: full read of the plan, ADRs 0001-0014, and the
load-bearing core/protocol classes; sampled reads across jdbc/compat; the full
unit suite executed (~752 tests); and a live exercise of the built driver against
a real PostgreSQL 16.14 server (SCRAM, TLS/channel-binding matrix, cancel,
COPY, LISTEN/NOTIFY, batch, codecs, statement cache). Environment limits and
what they leave unverified are stated inline and in section 8.

Verification environment caveats (read first):

- Maven Central is unreachable from this sandbox, so `mvn clean install` could
  not resolve dependencies (failure pasted in section 3, Phase 0). I instead
  compiled all four modules from source with `javac` on OpenJDK 21 (all main
  sources compile cleanly) and ran the unit suites under the JUnit Platform
  console (5.9.1 standalone; the project pins Jupiter 5.10+, a one-minor-version
  substitution). Spotless, enforcer, and JaCoCo gates were therefore not
  executed.
- Docker/Testcontainers is unavailable, so the 92 `*IT` classes did not run.
  As a partial substitute I installed PostgreSQL 16.14 locally and drove the
  compiled driver against it directly; every "live-verified" claim below means
  that. PG 17/18, PgBouncer, multi-host, and mutual-TLS paths remain unverified
  by me.

## 1. Executive summary

- Verdict: this is a genuinely good early-stage driver, far better than the
  usual "plan says done" project. Core protocol, auth, TLS, cancellation,
  transactions, COPY, LISTEN/NOTIFY, and the JDBC MVP surface all worked first
  try against a live PostgreSQL 16 server in my independent harness. The plan's
  checkboxes are, with a handful of exceptions detailed below, honest.
- The single biggest thing to fix next: the prepared-statement promotion path
  silently changes query semantics. `CoreConnection.prepare()` sends
  `Parse` with zero declared parameter-type OIDs (CoreConnection.java:293),
  while the unnamed path declares codec-derived OIDs (CoreConnection.java:204).
  Live-reproduced consequence: `execute("SELECT $1 + 1", List.of(5_000_000_000L))`
  succeeds four times and then hard-fails with `value "5000000000" is out of
  range for type integer` on execution 5, when prepareThreshold promotes it.
  Result column types also flip (int8 -> int4) at the threshold. This is a
  correctness landmine of exactly the class this project exists to avoid, and
  it also violates ADR-0012's own cache-key specification.
- Second most important: the statement cache key is SQL + search_path only, not
  SQL + parameter types + search_path as ADR-0012 requires; and user-defined
  ARRAY types (enum[]/composite[]/domain[]) never decode -- they fall back to
  raw text even after `resolveType`, despite C10.8 claiming them done.
- Concurrency discipline is real: zero `synchronized` anywhere in main code,
  all transports guard writes with `ReentrantLock`, the busy/single-threaded
  contract is enforced with clear errors, and cancellation is correctly
  out-of-band (live-verified: 57014 within 360 ms, connection reusable after).
- Security posture is strong and live-verified: SCRAM-SHA-256 and -PLUS with
  tls-server-end-point channel binding work against a real server in all three
  channelBinding modes; `verify-ca`/`verify-full` fail closed against an
  untrusted certificate; downgrade protection for `channelBinding=require` is
  implemented; secrets are clearable and redacted from URLs. The known
  weaknesses (plaintext-password-over-plaintext by default, plaintext cancel
  socket) are documented product choices, though the cancel-over-TLS gap is
  not surfaced in the plan.
- Test quality is high where it exists: 752 unit tests pass (one flaky test,
  section 4 finding 8; one failure is an artifact of my harness), tests pin
  behavior rather than restating code, and there is a wire-fixture corpus,
  fuzz tests, an ASCII gate, and a pinning-detection test. But roughly half of
  all test code is integration tests I could not run, and the JaCoCo floor is
  a very low 0.20 -- the honest coverage statement is "excellent within unit
  reach, unverified beyond it" (the project itself documents this fairly).
- Plan accuracy is unusually good but drifting at the edges: ADR-0014 and the
  entire batch array-rewrite feature (live-verified working) are not reflected
  in the plan (N5.3 still unchecked, intro still says "ADRs 0001..0013"), the
  JDBC conformance matrix contradicts the code in at least two rows, and a few
  `[x]` items overstate (C10.8, C10.9, C14.1 caveat).
- The performance road to N5 is credibly paved: zero-copy frame views, reused
  encoders, binary decode on the prepared path, and the array batch rewrite
  are already in. The blockers are pipelining (C11.4/N5.2, untouched), binary
  on the unnamed path (documented deferral), and the absence of any JMH
  numbers (N5.1 untouched) -- "faster than pgjdbc" is currently an unmeasured
  claim.
- pgjdbc drop-in (N4) is the largest remaining lift: the compat module is a
  thin but working shim (live-verified: `org.postgresql.Driver`, PGConnection
  unwrap, PSQLException with ServerErrorMessage), but the wrapper plan's
  workstreams A-D are mostly ahead, and `getMoreResults` returning multiple
  results, CALL/INOUT, scrollable-updatable gaps all bite real pgjdbc users.
- Resource-lifecycle risk to watch: a prepared statement closed or evicted
  while the connection is mid-stream leaks server-side for the connection's
  life (documented in follow-up.md, deferred); the read/write buffers never
  shrink after a huge message, pinning up to maxMessageLength per connection.

## 2. Scorecard

| Dimension | Rating | Justification |
| --- | --- | --- |
| Correctness / protocol fidelity | Adequate-to-Strong | Framing, auth, errors, transactions, cancel, COPY, NOTIFY all live-verified correct; pulled down by the confirmed prepare-threshold typing bug and user-type array decode gap. |
| Concurrency / I/O model | Strong | No `synchronized` in main code; ReentrantLock on all transports; busy-contract enforced; cancel out-of-band; one unexplained flaky interrupt-leak test. |
| Security | Strong | Live-verified TLS matrix incl. channel-binding require + downgrade refusal; verify-* fail closed; clearable secrets, redaction; plaintext cancel socket and prefer-default are documented tradeoffs. |
| Architecture / direction | Strong | Clean protocol <- core <- jdbc layering (one documented deviation, N4.4); pull-first stream model is coherent and JDBC sits naturally on it; ADR-0014 shows the SPI discipline holding. |
| Overall quality | Strong | Consistent style, dense javadoc that explains why, no TODO/FIXME anywhere, no dead code found in sampled reads, zero-dep protocol module confirmed. |
| Test coverage | Adequate | 752 passing unit tests that pin behavior + 92 ITs I could not run; unit-only JaCoCo floor of 0.20; jdbc unit coverage self-reported ~27% line. |
| Plan accuracy | Adequate-to-Strong | Checkbox honesty far above normal; specific overstatements (C10.8/C10.9), one un-recorded major feature (ADR-0014/N5.3), stale conformance matrix. |

## 3. Plan vs. reality reconciliation

Method: I verified every phase through the MVP cut line plus N1-N7 against
code, unit tests, my own live-server harness, and the git log (461 commits,
2026-06-19 to 2026-07-04). "Live" below means reproduced by me against
PostgreSQL 16.14. Items not individually listed in a table matched their
claimed status in my checks.

### Phase 0 -- Foundations (verdict: accurate, one honest open box)

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| C0.1-C0.8, C0.10 | [x] | Done | Modules, ADRs, enforcer/spotless config in poms; `.editorconfig` present |
| C0.9 CI workflow | [ ] | Partially done, correctly still open | `.github/workflows/ci.yml` exists (commit "build: add GitHub Actions CI with a PostgreSQL 14-18 integration matrix (C0.9)"); N1.6 correctly tracks that it has never run on a hosted runner |

Build attempt result (environment, not project, failure -- Maven Central is
blocked in this sandbox):

```
[ERROR] Non-resolvable import POM: ... org.junit:junit-bom:pom:5.14.3 ...
api.claude.com ... repo.maven.apache.org: 403 Forbidden
```

After compiling from source instead: all 4 modules compile cleanly on
OpenJDK 21 with zero warnings other than one deliberate deprecation site in
`PgPreparedStatement`.

### Phases 1-3 -- protocol module (verdict: genuinely done)

205/206 unit tests pass (the one failure, `ModuleDescriptorTest`, is an
artifact of my classpath-based harness omitting `module-info.class`).
`FrameReader` handles partial reads, computes totals in `long` to dodge
length overflow (N2.10's fix is present and tested), enforces
`maxMessageLength` before buffering a body, and rejects `length < 4`.
`DataRow` is a compact payload view with no per-column allocation. Fuzz tests
(`FuzzDecodeTest`) and the wire corpus (`wire-corpus/` fixtures, C2.13/C2.14)
exist and run. Zero runtime dependencies confirmed in
`pg-java-protocol/pom.xml` (test-only junit).

### Phases 4-9 -- core foundations through simple query (verdict: done)

Live-verified end to end: startup, ParameterStatus tracking, ReadyForQuery
transaction status, error fidelity (SQLSTATE 42P01 with server message),
multi-statement trailing error surfaced without breaking the connection
(N1.11/analysis-004 F1 fix confirmed live: `SELECT 1; SELECT 1/0` raises
22012, `isBroken()==false`). The pull-stream contract (transient row, close
released, drain-to-RFQ) is implemented in `PullResultStream` exactly as
ADR-0005 describes, including the subtle drain-error-on-close semantics.

Known documented limitation, correctly not claimed done: only the first
statement's results are exposed; `PgStatement.getMoreResults` hardcodes
`false` (PgStatement.java:319, "only one result is exposed in the first
cut"; deferred in follow-up.md under N3.4).

### Phase 10 -- type system (verdict: mostly done; two claims overstate)

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| C10.4 numeric NaN/Inf | [x] | Done | Live: core `getObject` on `'NaN'::numeric` throws a clear PgException (BigDecimal cannot represent it); JDBC `getDouble` returns `NaN`, `getString` returns "NaN" (pgjdbc parity) |
| C10.5 temporal | [x] | Done | Live differential, text and binary passes identical: date/time/timestamp(tz), `24:00:00` -> `LocalTime.MAX` (analysis-005 F3 fix confirmed live), +/-infinity sentinels, BC year 1 -> ISO year 0 |
| C10.8 arrays incl. enum/composite/domain arrays | [x] | **Incomplete** | Built-in arrays decode (live: `int4[]`, `text[]` incl. nulls and multi-dim). User-type arrays do not: `mood[]` returns the raw literal `{sad,ok}` as text even after `resolveType` on the array OID, because `TypeCache.queryAndRegister` (TypeCache.java:60-71) only handles typtype e/d/c and an array type is typtype 'b' |
| C10.9 type cache with invalidation | [x] | **Incomplete** | Cache exists and resolves enum/domain/composite (live-verified for enum), but "with invalidation" is only `reset()` (CoreConnection.java:580); no DDL detection exists, contradicting the ADR-0011 decision line 34 and TypeCache's own javadoc (TypeCache.java:20-22) |
| C10.10 range/multirange | [x] | Done | Live: `int4range`, `int4multirange` decode to PgRange/PgMultirange on both text and binary passes |

### Phases 11-12 -- extended protocol, prepared statements (verdict: works, with the audit's headline defect)

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| C11.1 unnamed fast path | [x] | Done | CoreConnection.java:204 pipelines Parse/Bind/Describe/Execute/Sync; live-verified |
| C11.2 portals + fetch size | [x] | Done (unit) | Bounded Execute + PortalSuspended resume pinned by unit tests ("fetchSize Execute framing" commit); not live-exercised by me |
| C11.4 pipelining | [ ] | Correctly open | No pipelining machinery exists |
| C12.1 prepared statements | [x] | **Done but defective** | `prepare()` drops declared parameter-type OIDs -- finding 1 below, live-reproduced |
| C12.2 threshold + cache | [x] | Done with documented residuals | Cache, threshold (default 5), search_path keying live-verified (my harness alternated search_path across 8 cached executions and always got the right table); 0A000-in-transaction and 26000-no-retry residuals honestly documented in follow-up.md; but the key omits parameter types (finding 2) |

### Phases 13-20, 22 -- transactions through multi-host (verdict: done within stated limits)

Live-verified: autocommit/explicit transactions and rollback semantics
(JDBC), savepoint code paths exist with unit tests; out-of-band cancel
(57014 in 360 ms, connection reusable, `broken=false`); statement timeout
(JDBC `setQueryTimeout(1)` cancelled `pg_sleep(10)` at ~1.03 s with 57014);
COPY IN/OUT round trip incl. `handledRowCount`; background LISTEN/NOTIFY
with the listen-guard (execute while listening correctly refused) and
stop-and-reuse; DISCARD ALL invalidating the statement cache transparently.
`reset()` (C15.3) and pooler-compatible mode (C16.1) exist with docs
(pooler-compatibility.md). Multi-host (C20.1) has code and unit tests
(failover test connects past a dead first host) -- not live-verified beyond
that. C14.1's checkbox does not mention that the cancel side connection is
always plaintext (finding 5).

### Phase 23 -- JDBC (verdict: MVP surface done and working)

Live-verified in one JDBC smoke run: DriverManager URL connect with
properties, `DatabaseMetaData` driver/product strings, DDL, PreparedStatement
with parameters, batch with per-element counts, generated keys accumulated
across the whole batch (analysis-005 F2 fix confirmed live: keys 1,2,3),
forward-only ResultSet by index and label, rollback semantics, query timeout,
SQLSTATE fidelity. Batch clear-on-failure is in a `finally`
(PgStatement.java:372-376). C23.15 and C23.16 correctly remain open (the
conformance matrix doc exists but its checkbox is under N3.5; see drift
finding 10).

### Phase 24 -- quality/release (verdict: accurately mostly open)

C24.2 (pinning test) and C24.4 (JaCoCo) are done and re-tracked under N1.7 /
N1.9; the rest (JMH, differential harness, fuzz expansion, docs site,
release engineering) are genuinely untouched, matching their open boxes.

### Post-MVP milestones N1-N7

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| N1.2 timeouts/maxFieldSize enforced | [x] | Done with a wrinkle | `setNetworkTimeout` is applied (CoreConnection.java:801-803) but silently reverted to the config default by `isValid(Duration)` and the listener loop (finding 6) |
| N1.4-N1.5, N1.7-N1.11 | [x] | Done | ASCII gate runs (I ran it: passes from repo root); pinning test exists (IT, not run here); QueryMode.SIMPLE with params throws a clear error (CoreConnection.java:184) |
| N1.6 CI stood up | [ ] | Correctly open | Workflow file exists; no evidence of a run |
| N2.1-N2.12 security cluster | [x] | Done | Live: 1 GiB default message cap in `SizeLimits.defaults()` (SizeLimits.java:10); channel-binding downgrade refusal implemented (ScramAuthentication.java:106-127); WARN-before-plaintext-disclosure code present; N2.10 overflow fix in FrameReader verified by reading + tests |
| N3.1 array/range/interval parameter binding | [x] | Done | Live: `List.of(1,2,3)` binds and round-trips (as text array literal) |
| N3.2 binary results broadly | [x] | Done on the named path only, as stated | Live differential pass 2 (prepared) matched pass 1 everywhere; unnamed-path binary correctly documented as deferred (follow-up.md, "describe-before-bind") |
| N3.3 DatabaseMetaData catalog queries | [x] | Done | getTables et al. query pg_catalog (PgDatabaseMetaData.java:839-846); 11 remaining shaped-empties are the deliberate N/A set; the class javadoc is stale (plan already notes this) |
| N3.4 JDBC type cluster | [ ] | Correctly open | getMoreResults/CALL-INOUT/keys-by-index residuals match follow-up.md |
| N3.5 conformance matrix | [x] | Done but **stale** | Matrix rows contradict code: `createArrayOf` listed DEFERRED but implemented (PgConnection.java:487-492), `setNetworkTimeout` listed "stored; not yet enforced" but enforced (PgConnection.java:542-549); the pinning test only covers the UNSUPPORTED set, so these drifted despite the "cannot silently drift" claim in the doc header |
| N3.6 JDBC ITs + PgBouncer | [x] | Exists, unverified here | 9 jdbc IT classes + core PgBouncer harness present; could not run |
| N4.1-N4.2, N4.5 | [x] | Done | Live: compat `org.postgresql.Driver` connect, `PSQLException` with `getServerErrorMessage()` populated |
| N4.3 vendor ring | [ ] | Mostly built, correctly open | PGobject/PGInterval/geometric/CopyManager/LargeObjectManager/PGSimpleDataSource/PGConnection shims exist; ITs partial (LargeObjectManagerIT landed post-plan-edit); getObject->PGobject read path still missing |
| N4.4 layering deviation | [ ] | Correctly open | `module com.jackdb.pgjava.jdbc` still `requires com.jackdb.pgjava.protocol` (pg-java-jdbc module-info.java:11); 7 jdbc files import protocol `Oids`/`TransactionStatus` directly |
| N5.3 batch insert rewrite | [ ] | **Done in code, plan not updated** | ADR-0014 + `jdbc/batch/*` SPI + v1 INSERT rewriter + ITs all landed (git log 2026-07-03/04); live-verified: `rewriteBatchUsingArrays=on` collapsed a 5-row INSERT batch into one array-parameter execution with correct per-element counts and NULL handling |
| N5.4 hot path | [x] | Done | Zero-copy frame views (Frame payload views the shared buffer), reused outbound encoder; pinned by tests per git log |
| N5.5 binary fast path | [ ] (partial noted) | Matches | uuid/date/time/timestamp binary decoders landed; numeric/others open |
| N5.1, N5.2, N5.6, N5.7, N6.x, N7.x | [ ] | Correctly open | No JMH module, no pipelining, no OTel/Micrometer, no release engineering anywhere in the tree |

### The MVP cut line, reconciled

Every "in scope" item on the MVP list works end to end, live-verified by me
except where noted: TLS+SCRAM connect (live), simple + extended query (live),
pull stream (live), scalar/temporal codecs (live differential), transactions
(live), cancellation and timeouts (live), prepared statements with
threshold+cache (live -- functioning, but carrying finding 1), JDBC
Driver/Connection/Statement/PreparedStatement/SQL-rewrite/forward-only
ResultSet/basic metadata/generated keys (live), simple DataSource (unit only),
batching (live), protocol 3.0 default (live: `negotiatedProtocolVersion() ==
196608`). Several "explicitly deferred past MVP" items are in fact already
done (arrays, ranges, UDT cache, large objects, LISTEN/NOTIFY, multi-host,
XA/pool DataSources, full metadata) -- the project overshot its own cut line.
What blocks calling the MVP shippable is not feature absence but finding 1,
the unrun CI/ITs (N1.6), and zero release engineering (N7.1).

## 4. Findings (ranked)

**F1. Prepared-statement promotion drops declared parameter types, changing
query semantics at prepareThreshold.**
Severity: High. Status: CONFIRMED (live-reproduced three ways).
Location: `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:293`
(`channel.send(new Parse(name, sql, new int[0]), ...)`) vs the unnamed path
at `CoreConnection.java:204` (`new Parse("", sql, encoded.typeOids())`).
Defect: below the threshold, parameters are declared with codec-derived OIDs
(Long -> int8, String -> varchar per `StringType`, LocalDate -> date); at and
above the threshold the named Parse declares nothing and the server infers.
Failure scenarios (all reproduced against PostgreSQL 16.14, default config):
(a) `conn.execute("SELECT $1 + 1", List.of(5_000_000_000L))` succeeds on
executions 1-4 and fails from execution 5 onward with
`value "5000000000" is out of range for type integer`;
(b) same query with `42L` silently flips the result column from oid 20/Long
to oid 23/Integer at execution 5 (getObject class change; ClassCastException
fuel for callers);
(c) `SELECT d + $1` with a String parameter changes error identity at
execution 5 (`operator does not exist: date + character varying` becomes
`operator is not unique: date + unknown`), demonstrating that success/failure
itself can flip for queries where varchar-vs-inferred typing matters; a
side-effect I also observed is that a `LocalDate` parameter bound to
`SELECT $1` comes back as text once promoted, where the unnamed path returns
a date column.
Fix direction: carry the declared type OIDs into promotion -- derive them at
`cacheNewStatement` (CoreConnection.java:276) from the current execution's
`ParameterEncoder` result and pass them to `prepare`, and include those OIDs
in the cache key (see F2) so a later execution with different Java types
re-prepares instead of colliding. This is also what pgjdbc does.

**F2. Statement-cache key omits parameter types, violating ADR-0012.**
Severity: Medium. Status: CONFIRMED (by reading; consequence follows F1).
Location: `CoreConnection.java:234`
(`String key = sql + '\0' + runtimeParameters.getOrDefault("search_path", "")`)
vs ADR-0012 line 23 ("per-connection LRU keyed by SQL + parameter types and
search_path").
Defect: two call sites executing the same SQL with different Java parameter
types share one server statement. Today this is masked because F1 discards
types entirely; once F1 is fixed by declaring OIDs, this key must grow the
OID vector or the second type-profile will Bind against a statement parsed
for the first.
Fix direction: fold the declared OID vector into the key when promoting.

**F3. User-defined ARRAY types never decode; C10.8's claim is wrong for
them.**
Severity: Medium. Status: CONFIRMED (live).
Location: `pg-java-core/src/main/java/com/jackdb/pgjava/core/TypeCache.java:60-71`
(switch on typtype handles only `e`, `d`, `c`; an array type is typtype `b`
with `typelem` set, falling into the "plain base type keeps the text/raw
fallback" default).
Failure scenario: `CREATE TYPE mood AS ENUM (...)`; `SELECT ARRAY['sad','ok']::mood[]`
returns the raw literal `{sad,ok}` as a String from `getObject`, both before
and after `resolveType('mood[]'::regtype::oid)`. JDBC `getArray` over such a
column will not produce elements.
Fix direction: in `queryAndRegister`, also select `typelem`/`typcategory`;
when typcategory is `A`, resolve the element OID and register an array codec
parameterized by the element codec (the machinery for built-in arrays
already exists in the codec layer).

**F4. Type cache has no DDL invalidation despite ADR-0011 and its own
javadoc.**
Severity: Medium-Low. Status: CONFIRMED absence (by reading); the stale-decode
consequence is PLAUSIBLE (not reproduced).
Location: `TypeCache.java:20-22` (javadoc promises invalidation "after DDL or
a search_path change"), but `typeCache.clear()` is reachable only from
`CoreConnection.reset()` (CoreConnection.java:580);
`invalidateStatementCacheIfSessionCommand` (CoreConnection.java:265) clears
only the statement cache. ADR-0011 decision line 34 requires DDL
invalidation.
Failure scenario: resolve a composite type's codec; `ALTER TYPE ... ADD
ATTRIBUTE` (same OID); subsequent decodes use the stale field list and
mis-map columns.
Fix direction: either hook `SessionCommands`-style detection for
ALTER/DROP TYPE (imperfect), expose an explicit `invalidateTypes()` (cheap,
honest), or re-describe composites on decode mismatch. At minimum, fix the
javadoc and the ADR to state what is actually provided.

**F5. Query cancellation always uses a plaintext side connection.**
Severity: Medium-Low. Status: CONFIRMED (by reading; live cancel worked over
a plaintext-permitted server).
Location: `pg-java-core/src/main/java/com/jackdb/pgjava/core/Cancellation.java:20`
("It is plaintext for now; cancellation over TLS is a refinement") and
`openSideConnection` (Cancellation.java:39-46), which never negotiates TLS.
Failure scenario: any deployment where the server or middleware only accepts
TLS connections at the transport level (TLS-terminating proxies, some managed
services, stunnel-fronted PG) -- `Statement.setQueryTimeout` and
`Statement.cancel` silently fail to reach the backend, so a runaway query
runs to completion. pgjdbc sends cancel over the same SSL configuration.
Plan item C14.1 is `[x]` with no caveat.
Fix direction: reuse the connection's negotiated TLS pathway (SSLRequest +
upgrade with the same SslMaterials) for the side connection; annotate C14.1
until then.

**F6. `isValid` and the notification listener silently revert a JDBC
`setNetworkTimeout`.**
Severity: Medium-Low. Status: CONFIRMED (by reading).
Location: `CoreConnection.java:701` and `CoreConnection.java:972` both restore
`config.socketTimeout()`; `setNetworkTimeout` (CoreConnection.java:801-803)
writes the override directly to the transport with no field recording it.
Failure scenario: `conn.setNetworkTimeout(exec, 5000); conn.isValid(2);` --
after `isValid`, the socket read timeout is back to the config default while
`PgConnection.getNetworkTimeout()` (PgConnection.java:552-554) still reports
5000. A pool that validates connections (`isValid` is exactly what pools
call) erases every application network timeout.
Fix direction: track the effective read timeout in CoreConnection and restore
that instead of `config.socketTimeout()`.

**F7. Read (and write) buffers never shrink; one large message pins memory
for the connection's lifetime.**
Severity: Low-Medium. Status: CONFIRMED (by reading).
Location: `pg-java-protocol/.../framing/FrameReader.java:169` (`ensureWritable`
grows, nothing shrinks) and `pg-java-protocol/.../buffer/PgWriteBuffer.java:45`
(`reset()` zeroes length, keeps capacity).
Failure scenario: a single 512 MB row (under the 1 GiB default cap,
SizeLimits.java:10) permanently holds a >=512 MB `byte[]` per connection; a
50-connection pool that ever sees such rows retains 25 GB. ADR-0008 says big
transient allocations are "released promptly" -- retention is currently
forever.
Fix direction: shrink-on-idle (e.g., in `PullResultStream.completeAndRelease`
or ReadyForQuery handling, reallocate down when capacity exceeds a
high-water threshold and the buffer is empty).

**F8. Flaky unit test: `PgConnectionsTest.loginTimeoutFiresWhenAuthStalls`
leaks a thread-interrupt flag under full-suite runs.**
Severity: Low (test reliability; possible hidden product race). Status:
CONFIRMED flaky (failed in 3 of 5 full-suite runs in my environment; passed
3/3 in isolation), root cause NOT isolated.
Location: test at `pg-java-core/src/test/java/com/jackdb/pgjava/core/PgConnectionsTest.java:221`
(`assertFalse(Thread.currentThread().isInterrupted())`); mechanism under test
is `LoginDeadline` (LoginDeadline.java:62-77), whose cancel/get/clear
discipline looks sound on inspection.
Caveats: my harness substitutes JUnit 5.9.1 for the project's 5.10+, and the
sandbox is slow; the flake may be environmental. It still deserves a look --
an interrupt flag escaping `connect()` would poison the caller's next
blocking call.
Fix direction: reproduce under the real build with `-Dsurefire.rerunFailingTestsCount`
or a tight loop; if real, audit `PgConnections.connectSingle`
(PgConnections.java:96-109) for any path where the deadline can fire after
`finish()` (e.g., a non-RuntimeException escaping `openHandshake` skips
`finish()` entirely -- the `catch (RuntimeException e)` at
PgConnections.java:97 does not cover Errors, leaving a live timer that will
interrupt the thread later).

**F9. `PgResultSet` date text-fallback truncates BC and 5-digit years.**
Severity: Low. Status: CONFIRMED by reading (acknowledged, still open --
analysis-005 carried it as unresolved).
Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgResultSet.java:375`
(`t.substring(0, Math.min(10, t.length()))` then `LocalDate.parse`).
Failure scenario: only reachable when the codec yields a non-java.time value
(unknown-type text fallback); `"0100-01-01 BC"` silently becomes AD
0100-01-01; `"10000-01-01"` throws a parse error.
Fix direction: parse the full PostgreSQL date grammar (era suffix) or route
through the core date codec.

**F10. Documentation drift cluster.**
Severity: Low individually, Medium collectively (this project's credibility
rests on its docs being true). Status: CONFIRMED.
- `docs/jdbc-conformance-matrix.md` rows for `createArrayOf` ("DEFERRED
  (N3.6)") and `setNetworkTimeout` ("stored; not yet enforced") contradict
  the code (PgConnection.java:487-492, 542-549). The matrix's own pinning
  test only guards the UNSUPPORTED set.
- `docs/plans/overall.md`: N5.3 unchecked though ADR-0014 and the full
  feature shipped with ITs (live-verified); the ADR index section still
  enumerates 0001..0013.
- `PgDatabaseMetaData` class javadoc (PgDatabaseMetaData.java:15-17) still
  says catalog methods "return correctly-shaped but empty result sets".
- `TypeCache` javadoc promises invalidation that does not exist (see F4).
- ADR-0004 states supported majors 18..14, but the final commits extend the
  IT matrix to PostgreSQL 9.1 and add version-gated behavior
  ("core: raise extra_float_digits on pre-12 servers", "jdbc: skip the array
  batch rewrite on servers without multi-arg unnest") -- the compatibility
  contract has quietly widened without an ADR update.

**F11. Residual defects the project already documented (verified still
present, listed for completeness, correctly tracked in docs/follow-up.md):**
0A000 transparent re-prepare inside an explicit transaction surfaces a
confusing 25P02 (CoreConnection.java:247); SQLSTATE 26000 is not retried;
`deallocate` no-ops while the connection is busy, leaking the server-side
statement for the connection's life (follow-up.md, "analysis-004 Medium/Low"
section); cleartext/MD5 credentials still cross plaintext channels by
default with a WARN (deliberate, N2.9). No action needed beyond keeping them
tracked; the busy-deallocate leak deserves a milestone number.

## 5. ADR assumption validation

| ADR | Assumption (one line) | Verdict | Evidence |
| --- | --- | --- | --- |
| 0001 I/O model | Blocking, virtual-thread-friendly, one thread per connection, no synchronized over I/O | HOLDS | Zero `synchronized` in all main source (grep); ReentrantLock in SocketTransport.java:34, TlsTransport.java:36, UnixSocketTransport.java:27; busy contract enforced (`requireIdle`), live-verified refusal while listening; pinning IT exists (not run here) |
| 0002 Module boundaries | protocol <- core <- jdbc, minimal deps, protocol zero-dep | HOLDS (one tracked deviation) | Protocol pom has test-only deps; core deps are exactly slf4j-api + ongres scram (module-info); jdbc requires protocol directly (module-info.java:11) -- known, tracked as N4.4 |
| 0003 Testing strategy | Units + golden fixtures + mock server + gated IT matrix | HOLDS | Wire corpus, LoopbackPgServer, ScriptedTransport all present and used; 92 IT classes behind a profile; the strategy's weakness is operational (CI never run), not structural |
| 0004 Compatibility contract | Majors 18..14, default protocol 3.0, capability gating | AT RISK (drifted, benignly) | Live: protocol 196608 default; capability gating exists (`serverVersion().atLeast(9,4)` gate in PgConnection.java:78); but the code/tests now target down to 9.1 while the ADR still says 14 -- update the contract |
| 0005 Pull-first streaming | One pull cursor under everything; adapters on top; busy-until-drained | HOLDS | PullResultStream is the single cursor for simple+extended (api-review-extended-path.md finding 1); JDBC forward-only ResultSet sits directly on it; live-verified busy contract and close-drain semantics |
| 0006 Native API | Deliberate, interface-first, not JDBC-shaped | HOLDS | Two API review checkpoints performed and recorded (docs/reviews/); 1-based Row indexing is PostgreSQL-idiomatic and consistent; surface is small and coherent |
| 0007 Exceptions | Unchecked typed tree rooted at PgException, SQLSTATE carried | HOLDS | Live: PgDataException/PgTimeoutException/PgTlsException observed with correct SQLSTATEs; JDBC mapping preserves state (42P01, 57014, 22012 live) |
| 0008 Buffers | Heap, bounded, reused; caps enforced pre-read; big allocations released promptly | AT RISK | Caps enforced pre-read (FrameReader length check before body); reuse real; "released promptly" is violated by never-shrinking buffers (F7) |
| 0009 TLS | Full sslmode spectrum, prefer default, verify-* real, channel binding policy | HOLDS | Live: prefer connected with TLS, verify-ca/full failed closed on untrusted cert, channel binding worked in all three modes incl. require against a PLUS-offering server; downgrade refusal coded (ScramAuthentication.java:118-126) |
| 0010 Secrets | Clearable at boundaries, zeroed after use, never logged | HOLDS | Secret.java clears and zeroes UTF-8 intermediates (Secret.java:52-63); ScramAuthentication zeroes on every exit incl. pre-return throw (ScramAuthentication.java:66-69, 96-100); Redaction covers URLs |
| 0011 Types | Safe session defaults; binary only for stable built-ins; per-DB user-type cache with invalidation | AT RISK | Defaults forced (DateStyle/IntervalStyle observed in live decode); binary policy correct; the invalidation clause is not implemented (F4) and user-type arrays missing (F3) |
| 0012 Prepared statements | Threshold + unnamed fast path + cache keyed by SQL + parameter types + search_path | VIOLATED | Key omits parameter types (CoreConnection.java:234) and promotion drops declared OIDs (F1/F2); everything else in the ADR (threshold, transparent 0A000 re-prepare, pooler-off switch) is implemented |
| 0013 Pooler compat | Pooler mode + documented unavailable features | HOLDS | `poolerCompatible()` builder (PgConnectionConfig.java:412-413 zeroes threshold/cache), pooler-compatibility.md, PgBouncer IT harness present (not run here) |
| 0014 Batch array rewrite | Opt-in, versioned, INSERT-only-safe rewrite SPI | HOLDS | Live-verified end to end; correctly opt-in (`rewriteBatchUsingArrays`), version-gated at 9.4, per-element counts preserved |

## 6. What is left to do

### (a) To reach the stated MVP cut line (ship-blocking, ordered)

1. Fix F1+F2 together (declared param OIDs through promotion; OIDs in the
   cache key). Everything else about the MVP works; this is the one defect a
   first user will hit in week one. Depends on nothing.
2. Get CI actually running (N1.6): unit job on push, the PG 14-18 (now 9.1-18)
   IT matrix on a schedule. Until the 92 ITs run somewhere repeatable, half
   the test suite is decoration. Depends on nothing; unblocks trust in
   everything else.
3. Triage the F8 flake under the real build (cheap; either fix the test or
   find a real race).
4. F6 (network-timeout restore) -- small, pool-facing, worth fixing before
   anyone puts a pool in front of it.
5. Release engineering minimum (subset of N7.1): versioning, Maven Central
   publication path. An MVP nobody can depend on is not released.

### (b) To reach pgjdbc drop-in parity (N4)

1. Execute the pgjdbc-wrapper plan workstreams A-D (property mapping, URL
   semantics, exception surface, type surface). The compat skeleton is
   proven live; the volume is in property/behavior parity.
2. Multiple result sets (`getMoreResults`) -- needs the core
   `nextResult()` contract change described in follow-up.md; touches
   PullResultStream/ADR-0005. Do it before the API freezes (N7.3).
3. CALL/INOUT with `escapeSyntaxCallMode` (follow-up.md N3.4 item).
4. F3 (user-type arrays) and the getObject->PGobject read path (N4.3
   residual) -- pgjdbc users lean on both.
5. F5 (cancel over TLS) -- pgjdbc parity in TLS-only environments.
6. Scrollable/updatable ResultSet ITs (exists in code, unverified; N8.2 for
   the deeper parts).
7. N4.6: write the compat-scope statement so "drop-in" has a defined edge.

### (c) To reach the "best driver" bar (N5-N7)

1. N5.1 JMH harness with pgjdbc comparisons first -- no perf claim without a
   number; it also decides whether N5.5/N5.7 matter.
2. N5.2/C11.4 pipelining. This is the structural advantage over pgjdbc and
   the hardest remaining engineering; the error-boundary design should be
   ADR'd before code. N6.4 (native pipelining ergonomics) depends on it.
3. Describe-before-bind binary for the unnamed path (documented deferral) --
   gated by a knob; interacts with N5.5 (more binary codecs, numeric
   especially).
4. F7 buffer shrink policy (memory behavior under pools is a "best driver"
   criterion).
5. N5.6 differential harness vs libpq/pgjdbc -- the cheapest way to keep the
   correctness lead permanent.
6. N6.1 observability, N6.3 row mapping, then N7 (docs, API freeze,
   reproducible signed releases). N7.3's freeze must come after (b)2's
   contract change.

## 7. Recommended plan edits (docs/plans/overall.md)

1. C12.1/C12.2: add a correction note for F1/F2 ("promotion drops declared
   parameter type OIDs; cache key lacks the type vector, contra ADR-0012")
   and open a numbered fix item; do not leave them plain `[x]`.
2. C10.8: annotate "user-defined element arrays (enum/composite/domain) do
   not decode; text fallback only" or split the claim.
3. C10.9: strike "with invalidation" or scope it to `reset()`; align
   TypeCache javadoc and ADR-0011.
4. C14.1: add the plaintext-cancel caveat with a pointer to a new item
   (cancel over TLS).
5. N5.3: mark done via ADR-0014 (opt-in `rewriteBatchUsingArrays`), noting it
   shipped as the array rewrite rather than pgjdbc's VALUES rewrite; update
   the plan's ADR index to 0001..0014.
6. N1.2: annotate the isValid/listener restore defect (F6).
7. Regenerate docs/jdbc-conformance-matrix.md rows for createArrayOf and
   setNetworkTimeout; extend `JdbcConformanceMatrixTest` to pin FULL/LIMITED
   rows, not just UNSUPPORTED, so the matrix cannot drift again.
8. ADR-0004: update the supported-version floor to match the 9.1-18 matrix
   the tests now target, or gate the pre-14 tests until the contract changes.
9. Promote the busy-deallocate server-side statement leak from a
   follow-up.md paragraph to a numbered milestone item.
10. Fix the stale PgDatabaseMetaData class javadoc (one line).

## 8. Open questions (could not determine here)

1. Do the 92 integration tests actually pass on PG 14-18 (and the new
   9.1-13 matrix)? Evidence needed: one green CI run of
   `mvn verify -Pintegration-tests` per matrix entry. My local PG16 smoke
   strongly suggests yes for the core paths, but TLS-container, PgBouncer,
   MD5, direct-TLS, and multi-version gates are unexercised by me.
2. Is F8 a harness artifact or a real interrupt leak? Evidence: rerun the
   full unit suite ~20x under the project's own Maven build (JUnit 5.10) and
   see whether `loginTimeoutFiresWhenAuthStalls` ever fails; if yes, add
   tracing to `LoginDeadline.trip`/`finish` and audit the
   non-RuntimeException path noted in F8.
3. Do Spotless, enforcer, and the JaCoCo 0.20 gates currently pass at HEAD?
   (Blocked here by Maven Central access; the last commits claim green.)
4. Real coverage numbers per module (the plan cites jdbc ~27% unit line
   coverage; a JaCoCo report would quantify how much the ITs add).
5. Behavior of mutual TLS (client cert/key) end to end -- implemented,
   admitted untested (follow-up.md N2.5 section); needs the cert-auth
   container IT sketched there.
6. Whether `getObject` on money/inet/etc. returning driver-specific classes
   vs pgjdbc's PGobject will break migrating apps -- needs the N4.6 scope
   statement plus a differential run of pgjdbc's own test suite against the
   compat jar (the true N4 acceptance test).
7. Performance vs pgjdbc: entirely unmeasured (no JMH module exists). N5.1
   is the evidence-generator.

## Appendix: what I read vs sampled

Read in full: FrameReader, Frame, DataRow, SizeLimits (protocol);
CoreConnection, PullResultStream, WireChannel, ExtendedQueryResultStream,
ParameterEncoder, PreparedStatementCache, TypeCache, LoginDeadline,
Cancellation, ScramAuthentication, Secret, SocketTransport (core); SqlParser
(lexer core), PgStatement (execute/batch/timeout), PgConnection (config
surface), module-infos, all poms; overall.md, all 14 ADRs, follow-up.md,
analysis-005, conformance matrix, pooler doc, IT handoff, wrapper plan.
Sampled: TemporalCodecs, ScalarCodecs, Redaction, PgWriteBuffer,
TlsTransport/UnixSocketTransport (lock discipline only), PgResultSet
(temporal + warm-up regions), PgDatabaseMetaData (structure + getTables),
PgCallableStatement, PgXAResource, batch package, compat module (via live
smoke). Not read: most of the 92 IT classes (relied on the handoff doc +
my own live harness), StartupOrchestrator and SslMaterials in full,
NotificationListener internals, LargeObjects internals, multi-host selection
logic beyond its tests, analysis-002/003/004 in detail, the scroll/updatable
ResultSet implementation. No silent truncation beyond this list.