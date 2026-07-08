# analysis-012 -- comprehensive due-diligence audit (plan vs code, phases 0-24 and N1-N8)

Date: 2026-07-08. Tree: master @ aa0feb1 (clean). Auditor basis: full local
build + unit tests, full Testcontainers integration run, and eleven targeted
deep-read audits (plan reconciliation phases 0-24 and N1-N8; protocol
framing/codecs; auth/TLS/secrets; concurrency/lifecycle; value codecs; extended
query/cache/cancel; JDBC + pgjdbc-compat; test/dependency hygiene;
architecture/ADR validation).

Coverage statement: all four driver modules were read deeply at the file level
by at least one auditor; pg-java-bench internals and the compat-suites/ python
harness were surveyed but not line-audited; docs/reviews/ was skimmed only.

Build evidence (no failures to paste -- both runs green):

- `mvn clean install`: BUILD SUCCESS, 134 test classes, 0 failures/errors.
- `mvn clean compile test verify -Pintegration-tests`: BUILD SUCCESS in 1:20
  min wall clock; ~1,469 tests total across protocol (231), core (355 unit +
  477 IT-phase), jdbc, pgjdbc-compat, and bench; 0 failures, 0 errors, 0
  skipped; jacoco-it.exec confirms the Docker-backed ITs really executed.

## 1. Executive summary

- **Verdict: this is a genuinely strong driver, and it is further along than
  its own plan admits.** Every plan checkbox sampled (dozens, across all
  phases) was backed by real code and the named tests; the dominant drift is
  *conservative* -- finished work still marked open. Zero Critical findings;
  four High findings, none in the wire path.
- **The protocol module is production-grade.** The three classic wire-decoder
  killers (trusted length prefixes, allocation from untrusted counts,
  signed/unsigned confusion) are each explicitly defended, commented with the
  attack they block, and covered by targeted tests including the
  `1 + 0x7FFFFFFF` overflow case. Findings there are Low, edge-of-envelope only.
- **The single biggest thing to fix next is not code: it is that CI has never
  run.** `.github/workflows/ci.yml` is complete and well-formed, but the sole
  git remote is `nuc07.local`, so GitHub Actions has executed zero runs. N1's
  "green CI", N2's "security matrix runs in CI", and the non-pinning proof (an
  IT) all silently rest on manual local discipline. Everything in this audit
  that says "tested" means "tested when someone remembers to run it".
- **Highest code-level risk: the shared timeout timer does blocking network
  I/O.** `QueryTimers` is a single daemon thread; the cancel action it runs
  opens a TCP/TLS or Unix-socket side connection with, in the Unix case, no
  connect timeout at all. One unreachable cancel target head-of-line-blocks or
  permanently disables every query timeout and login deadline JVM-wide.
- **Security posture is well-designed and mostly holds; one ADR-0010 clause is
  VIOLATED.** sslmode enforcement, verify-full hostname verification,
  downgrade resistance, channel-binding enforcement, and the
  CVE-2021-23222-class pre-handshake injection are all correct by
  construction. But cleartext/MD5 password bytes persist un-zeroed in the
  reusable `PgWriteBuffer` after flush, and the entire
  mTLS/CRL/SNI/min-max/custom-context/expired-cert matrix has zero automated
  tests (the plan admits this but keeps the boxes checked).
- **The JDBC adapter is real, broad, and honest about gaps -- with two High
  correctness findings:** `getObject` returns java.time types where every
  ported pgjdbc app expects `java.sql.Timestamp`/`Date`/`Time`, and the SQL
  escape parser lets `IllegalArgumentException` escape
  `prepareStatement`/`nativeSQL` instead of `SQLException`.
- **pgjdbc drop-in (N4) status: the baseline's "0 failures" overstates
  parity.** 3,821/3,865 test cases pass, but 178 of pgjdbc's test *classes* --
  including nearly all the deep jdbc2/3/4 behavioral suites (StatementTest,
  PreparedStatementTest, ResultSetTest, BatchExecuteTest, DatabaseMetaDataTest,
  TimestampTest, GetObject310Test) -- never compile against the compat
  surface. Closing exclusions, not fixing failures, is the N4 critical path.
- **Performance (N5) is credible now, not aspirational.** Native throughput is
  99-128% of pgjdbc across workloads with the read side already allocating
  *less* (69-75%). The 2-2.8x allocation excess is concentrated on the
  encode/write side with specific, identified causes (per-execute
  parameter-resolution machinery, temporal codecs lacking write-through
  encoders, per-execute object churn, rewrite-path boxing). Pipelined batch
  execution is already implemented (windowed Bind/Execute with one Sync per
  window), contrary to the plan's open checkbox.
- **Codecs are careful and broadly correct; two Medium gaps:** binary-format
  numeric NaN/Infinity columns throw even via `getString` (a regression vs
  simple-query mode, since numeric prefers binary), and invalid UTF-8 from the
  server silently becomes U+FFFD, contradicting ADR-0011's fail-loudly
  guarantee.
- **The prepared-statement cache survived its audit history well**
  (parameter-OID keying, encode-once promotion, deferred deallocation all
  verified real), with two Medium residuals: the 0A000 transparent re-prepare
  retries inside an already-failed transaction (masking the real error with
  25P02), and app-issued `DEALLOCATE ALL` is not detected (subsequent execute
  fails with 26000, unrecovered).
- **Claimed-done-but-untested surfaces to close:** DatabaseMetaData's seven
  hand-written catalog queries (never run against a server; a test javadoc
  falsely claims they are), `PgSimpleDataSource` (an MVP bullet with zero
  functional tests), `targetServerType`/load-balancing selection, and the
  XA/pooled DataSource ring.
- **Architecture is fit for the "best driver" ambition, with three pre-1.0
  lockdown items:** the 1,569-line concrete `CoreConnection` has become the de
  facto public API (the `PgConnection` interface is a 9-method vestige);
  protocol-module types are welded into the public surface
  (`requires transitive`, codec SPI on `PgWriteBuffer`/`ByteSlice`); and the
  pervasive zero-copy flyweight contracts are enforced by comment only.
- **Engineering hygiene is exemplary:** zero TODO/FIXME, zero disabled tests,
  zero swallowed exceptions in driver code, real golden-byte fixtures,
  enforcer + spotless + ASCII gate + reproducible-build timestamp, and a
  deferral ledger (docs/follow-up.md) that matched reality on every spot check
  but one.

## 2. Scorecard

| Dimension | Rating | Justification |
|---|---|---|
| Correctness (wire/core) | Strong | No Critical/High wire defects; framing, auth, extended-query sequencing, transactions, COPY, LISTEN/NOTIFY all traced sound; residuals are Medium edge cases. |
| Correctness (JDBC surface) | Adequate | Real lexer, real catalog queries, correct wasNull/exception mapping; but getObject temporal mapping, IAE leakage, Calendar variants, and multi-result handling diverge from spec/pgjdbc. |
| Concurrency / I/O model | Adequate | ADR-0001 discipline genuinely holds (one benign `synchronized`, ReentrantLock transports, real JFR pinning test); the timer/cancel cluster and listener-thread shared state need fixing. |
| Security | Adequate | Design and enforcement are strong and verified; one ADR-0010 clause violated (auth buffer zeroing) and the TLS trust-material matrix is entirely untested. |
| Architecture | Strong | Layering holds and enables the perf goals; risks are API-freeze items (god class, protocol-type leakage), all fixable pre-1.0. |
| Overall quality | Strong | Exceptional hygiene and self-honesty; the codebase comments cite its own audit findings by ID. |
| Test coverage | Adequate | ~1,469 real tests incl. 93 IT classes and PgBouncer jobs; but named dark corners (mTLS, DBMD catalog, DataSource, XA) and no CI execution ever. |
| Plan accuracy | Strong | Unusually honest; every [x] verified; drift is conservative staleness (analysis-010/011 never folded in), not inflation. |

## 3. Plan vs. reality

### Phases 0-14 (protocol, core, auth, TLS, types, extended query, transactions, cancel)

| Phase | Verdict | Notable deltas (evidence) |
|---|---|---|
| 0 Foundations | Done, honest | C0.9 CI correctly open: ci.yml written (PG 14-18 matrix) but never executed -- remote is nuc07.local, not GitHub. |
| 1 Primitives | Done | Doc drift: plan says max-message "default unlimited"; code defaults to a 1 GiB cap (FrameReader.java:34) -- safer than documented. |
| 2 Messages | Done | Corpus note accurate: 14 spec-derived fixtures; no extended-query/COPY/SASL/proxy captures (wire-corpus/). |
| 3 Codec facade | Done | Fuzz tests genuinely assert no-allocation on hostile lengths (FuzzDecodeTest.java:69-85). |
| 4-5 Core foundations, transport, config | Done | C5.7 "(it)" label wrong: unix-socket test is a Docker-free unit test; no IT against real PG over a unix socket. |
| 6 Startup/walking skeleton | Done | C6.2 "(it)" label wrong: no IT uses trust auth (all ITs use password/SCRAM); functionally moot. |
| 7 TLS | Code done; test debt real | No expired-cert test despite C7.2 promising it (TlsIT covers untrusted-CA + hostname mismatch only); mTLS/CRL/SNI/min-max/custom-context: zero tests (plan admits, keeps [x]). |
| 8 Auth | Done, rigorous | Secret zeroing verified on all paths incl. exceptions (StandardAuthenticator.java:92-118, ScramAuthentication.java:66-69). |
| 9 Pull stream | Done | ParameterStatus genuinely applied to live session state. |
| 10 Type codecs | Done | Both analysis-007 corrections (user-defined arrays via typcategory 'A', type-cache invalidation) verified real (TypeCache.java:60-94). |
| 11 Extended query | Done except C11.4 | C11.4 (pipelining API) honestly open but ~half-implemented: windowed pipelined batch exists (CoreConnection.java:478-637). |
| 12 Prepared cache | Done | A7-F1/F2 fix verified: key = SQL + search_path + parameter OIDs, encode-once promotion (CoreConnection.java:311,394). |
| 13 Transactions | Done | SET SESSION CHARACTERISTICS deliberately not sent (BEGIN-time application); checklist wording overstates. |
| 14 Cancel/timeouts | Done | TLS-aware cancel (Cancellation.java:68-75) and read timeouts on all three transports verified. |

### Phases 15-24 (lifecycle, poolers, COPY, NOTIFY, LOs, multi-host, JDBC, hardening)

| Phase | Verdict | Notable deltas |
|---|---|---|
| 15 Lifecycle | Done | DISCARD ALL reset, graceful Terminate, bounded isValid, 8+7 ITs. |
| 16 Pooler compat | Done, exceeds claim | Four query modes + six PgBouncer ITs. |
| 17 COPY | Done | Both directions with strong error-path ITs; C17.3 helpers correctly open. |
| 18 LISTEN/NOTIFY | Done | Background listener + idle poll; annotation matches code exactly. |
| 19 Large objects | Done | 64-bit seek/tell present. |
| 20 Multi-host | Implemented, undertested | Only connect-failover tested; targetServerType/loadBalanceHosts selection has no test of any kind (PgConnections.java:79 probe unverified). |
| 21 Replication | Correctly absent | -- |
| 23 JDBC | Substantially real | Two genuine gaps: PgSimpleDataSource has zero functional tests; DBMD catalog SQL (PgDatabaseMetaData.java:845-1389, seven queries) never executed against a server, and PgDatabaseMetaDataTest's javadoc falsely claims ITs cover it. Three stale "still open" notes where fixes already landed (C23.11/C23.13/C23.16). |
| 24 Hardening | 2 of 8 done | Pinning IT (real JFR assertion) and JaCoCo gate verified; benchmarks/differential/release items genuinely open. |

### MVP cut line

Every in-scope bullet works end to end with real tests **except** "a simple
DataSource" (implementation exists, no test ever calls
`PgSimpleDataSource.getConnection()`) and "basic DatabaseMetaData" beyond
version methods. The MVP is code-complete; what is missing is verification,
not features.

### Post-MVP N1-N8

| Milestone | Verdict |
|---|---|
| N1 correctness/CI | Substantially done minus its keystone: CI has never run. N1.14 is *fixed in code but still marked open* (deferred-deallocation queue, CoreConnection.java:716-746, commit daccd44). |
| N2 secure-by-default | All twelve items verified in code and unit tests; "runs in CI" exit criterion unmet. |
| N3 features | Done as scoped; multi-results/CALL deferred as documented. |
| N4 drop-in | Honest "in progress"; further along than the text (cancelQuery landed, PgConnectionImpl.java:220). Real gap = the 178 excluded pgjdbc test classes. |
| N5 performance | Pipelining/batch rewrites/zero-copy landed and verified; JMH micro-harness absent (zero JMH anywhere); A9-F3 fixed but still marked open; benchmark narrative cites stale run 002/003 numbers (run 006 shows default batch-insert *ahead*, and scratch 20260708 shows 92-94%). |
| N6 observability | Not started, correctly unchecked (zero micrometer/otel hits). |
| N7 release | Only the reproducible-build timestamp exists. |
| N8 advanced | Untouched except the real XA xid-tracking pull-forward. |

Systemic reconciliation finding: **the plan stopped absorbing its own review
loop at analysis-010/011.** Those two rounds exist in docs/ and produced landed
commits (cac907c, daccd44, 8ce9b87...), but overall.md contains zero references
to them -- the root cause of every stale-open item above.

## 4. Findings (ranked)

### High

1. **[High] [CONFIRMED] .github/workflows/ci.yml / git remote** -- CI is
   authored but has never executed anywhere. Scenario: any regression in the
   93 IT classes (TLS, SCRAM, PgBouncer, cancellation) ships undetected unless
   a human runs `-Pintegration-tests` locally. Fix: push to a GitHub (or
   equivalent) remote and get one green hosted run; only then flip C0.9/N1.6.
2. **[High] [CONFIRMED] QueryTimers.java:17 + Cancellation.java:35-58** -- the
   JVM-wide timeout scheduler is a single thread whose cancel task performs
   blocking connect/TLS/write; the Unix-socket cancel connect has no timeout
   at all. Scenario: one hung cancel target stalls or permanently disables
   every query timeout and login deadline in the process. Fix: timer thread
   only spawns a virtual thread for the cancel action; bound the unix-socket
   connect.
3. **[High] [CONFIRMED] PgResultSet.java:397-406** -- `getObject` returns
   java.time types (LocalDateTime/OffsetDateTime/LocalDate/LocalTime) where
   JDBC Appendix B and pgjdbc return java.sql.Timestamp/Date/Time. Scenario:
   any ported app doing `(Timestamp) rs.getObject("created_at")` (Hibernate,
   MyBatis, JdbcTemplate) throws ClassCastException; GetObject310Test is
   excluded from the baseline so nothing pins this. Fix: remap by column OID
   in getObject(int), keep java.time via getObject(col, Class).
4. **[High] [CONFIRMED] SqlParser.java:300 via PgConnection.java:213-229** --
   unrecognized JDBC escapes (`{limit 10}`, typos) throw
   IllegalArgumentException through prepareStatement/nativeSQL instead of
   SQLException. Fix: catch and rethrow as SQLSyntaxErrorException; consider
   supporting `{limit}`.

### Medium

5. **[Medium] [CONFIRMED] compat-suites/pgjdbc/baselines/REL42.7.13.json** --
   178 pgjdbc test classes (incl. nearly all jdbc2/3/4 behavioral suites) are
   excluded as uncompilable; "0 failures" measures only the shallow portable
   subset. Fix: treat exclusion-closing as the N4 backlog, prioritized by
   cluster (test/jdbc2: 51 classes).
6. **[Medium] [CONFIRMED] PgWriteBuffer.java:61-66** -- ADR-0010 violation:
   `reset()` never zeroes, so cleartext/MD5 password bytes persist in the live
   per-connection encoder array after flush. Scenario: heap dump after
   `sslmode=disable` + cleartext auth recovers the password despite the char[]
   discipline. Fix: zero the buffer after auth-phase flushes.
7. **[Medium] [CONFIRMED] ScalarCodecs.java:335-338 + SimpleRow.java:54-69** --
   binary numeric NaN/+-Infinity throws from getObject *and* getString on the
   prepared/binary path, while simple-query mode returns "NaN". Fix:
   special-case the three non-finite sign words in getString, or stop
   preferring binary for numeric.
8. **[Medium] [CONFIRMED] AbstractCodec.java:69-71, SimpleRow.java:73-77,
   PgEncodings.java:24-37** -- invalid server bytes silently decode to U+FFFD
   (e.g. SQL_ASCII databases), contradicting the fail-loudly principle. Fix:
   CharsetDecoder with REPORT wrapped in PgException; warn/fail on SQL_ASCII
   at bootstrap.
9. **[Medium] [CONFIRMED] CoreConnection.java:293-302** -- 0A000 transparent
   re-prepare retries inside an already-failed explicit transaction; the
   retry's Parse fails 25P02, masking the original error. No test anywhere
   exercises the 0A000 path. Fix: retry only when transactionStatus != FAILED;
   add the test.
10. **[Medium] [CONFIRMED] SessionCommands.java:45-62** -- app-issued
    `DEALLOCATE ALL` is not detected by the statement cache; next execute of a
    promoted statement fails with 26000, unrecovered (the driver's own IT
    deliberately avoids re-executing). Fix: add `deallocate` to
    invalidatesStatementCache or treat 26000 as re-preparable.
11. **[Medium] [CONFIRMED trace] CoreConnection.java:525 vs 550** --
    `executeBatch` lacks the unbusy-on-encode-failure guard the
    single-statement paths have; a codec throwing at append time leaves an
    actually-idle connection permanently "busy". Fix: mirror the catch (unbusy
    if nothing flushed, broken if mid-window).
12. **[Medium] [CONFIRMED] CoreConnection.java:761-777 +
    PullResultStream.java:173-177** -- query-timeout disarm uses
    `future.cancel(false)`; an already-running cancel task can deliver its
    CancelRequest after the connection moved on, killing the *next* query with
    57014. LoginDeadline solves this exact race with `future.get()`; the query
    path does not. Fix: wait for in-flight task on disarm, or per-query epoch
    check in the timer action.
13. **[Medium] [CONFIRMED] PgSqlExceptions.java:44-50 + compat
    Driver.java:76** -- the compat module's JVM-global exception factory makes
    *native-driver* users on the same classpath receive flat PSQLException,
    breaking `catch (SQLTimeoutException)` /
    `catch (SQLIntegrityConstraintViolationException)`. Fix:
    SQLSTATE-class-appropriate PSQLException subtypes, or per-connection
    factory scoping.
14. **[Medium] [CONFIRMED] PgResultSet.java:544-556,
    PgPreparedStatement.java:337-349** -- Calendar-parameterized temporal
    getters/setters silently ignore the Calendar; values shift by JVM-zone
    offset vs pgjdbc. Fix: honor the Calendar's zone in conversion.
15. **[Medium] [CONFIRMED] PgStatement.java:137-146** -- maxRows/fetchSize are
    not applied on the scrollable branch: `TYPE_SCROLL_INSENSITIVE` +
    `setMaxRows(10)` materializes the entire table in memory. Fix: cap during
    drain.
16. **[Medium] [CONFIRMED] PgResultSet.java:1219 (PgBlob/PgClob)** -- Blob/Clob
    are in-memory bytea/text wrappers, not large-object-backed as in pgjdbc;
    apps storing LOs via oid columns get oids, not data. Documented deferral,
    but it is silent-wrong-data-shaped for ports.
17. **[Medium] [PLAUSIBLE] CoreConnection.java:1225-1238, 1374-1377** -- while
    the background notification listener runs, it mutates `warnings`
    (ArrayList) and `runtimeParameters` (LinkedHashMap) that the owner thread
    may concurrently read: ConcurrentModificationException or torn map reads.
    Fix: concurrent collections for those two, volatile sessionState.
18. **[Medium] [CONFIRMED, untested-surface class]
    PgDatabaseMetaData.java:845-1389; PgSimpleDataSource.java;
    PgConnections.java:79; PgXADataSource/PgConnectionPoolDataSource** -- four
    shipped, advertised surfaces with zero server-side (or any) tests: DBMD
    catalog queries, the MVP DataSource, targetServerType selection, and the
    XA/pooling ring. A typo in any hand-written catalog query breaks
    Flyway/Hibernate/DBeaver with no CI signal.

### Low (selected)

19. **[Low] [CONFIRMED]** TlsContexts.java:92-99 -- SNI suppressed for any
    hostname starting with a digit (`1a.db.example.com`); use a real
    IP-literal parse.
20. **[Low] [CONFIRMED]** TemporalCodecs.java:120-128 -- BC/year-0 LocalDate
    encodes to text PostgreSQL rejects ("0000-01-01", "-0043-03-15" instead of
    "0044-03-15 BC"); decode direction is correct, so read-modify-write
    round-trips fail.
21. **[Low] [CONFIRMED]** FrameReader.java:214 and PgWriteBuffer.java:97 --
    int-overflow on bounds checks near 2 GiB buffers surfaces as
    ArrayIndexOutOfBoundsException instead of a controlled ProtocolException;
    compute in long (the slow path already does).
22. **[Low] [CONFIRMED]** PasswordMessage encodes via writeBytes + NUL,
    skipping the embedded-NUL check every other C-string writer enforces.
23. **[Low] [CONFIRMED]** SimpleRow.java:69 -- getString differs between wire
    formats for the same value (binary bool "true" vs text "t"; timestamp 'T'
    vs space; date infinity spelled out vs "+999999999-12-31"): behavior
    changes when a statement is promoted to prepared.
24. **[Low] [PLAUSIBLE]** MiscCodecs.java:86-100 money decode silently wrong
    1000x under non-C lc_monetary; TemporalCodecs.java:352-364 interval hours
    overflow int with raw NumberFormatException; SimpleRow.java:290-323 binary
    fast paths skip length validation; ArrayCodecs.java:158-190 no ndim/dims
    cap on hostile input (error-hygiene only).
25. **[Low] [CONFIRMED]** PgDriverTest mutates DriverManager + system
    properties without `@Isolated` (direct AGENTS.md violation, flake vector
    under class-concurrency); PgResultSet.java:49-55 javadoc claims "never
    updatable" while the file implements updatable support; refreshRow
    silently no-ops (PgResultSet.java:1013); setClientInfo ignores unsupported
    properties instead of SQLClientInfoException; statement warnings are
    connection-scoped; getMoreResults hardcodes false (documented "first
    cut"); query timeout has no second stage if the cancel never lands;
    requireIdle is non-atomic check-then-act (misuse detection best-effort).

## 5. ADR assumption validation

| ADR | Assumption | Verdict | Evidence |
|---|---|---|---|
| 0001 I/O model | No synchronized across I/O; VT-friendly blocking | HOLDS | Only `synchronized` in main src is PgDriver.register/deregister (no I/O); ReentrantLock in all 3 transports; real JFR pinning IT (plaintext-only scope caveat). |
| 0002 Boundaries | jdbc -> core -> protocol, strict | AT RISK | Holds for the 3 named modules (jdbc imports zero protocol; core has zero java.sql); but core `requires transitive` protocol and pgjdbc-compat reaches into core (11 files) and protocol (PgConnectionImpl.java:6) with no written rule. |
| 0003 Testing | Golden fixtures, mock server, gated ITs, fuzz | HOLDS | All present; corpus is spec-derived and thin (14 fixtures), honestly labeled. |
| 0004 Compat contract | 3.0 default, capability gating, var-length keys | HOLDS | ProtocolVersionPolicy default V3_0; BackendKeyData variable-length with open upper bound (deliberate, documented). |
| 0005 Pull streaming | Cursor-only read path, transient Row | HOLDS | One read path; adapters are interface defaults; busy contract enforced and tested. |
| 0006 Public API | Interface-first, impl behind it | AT RISK (outgrown) | PgConnections returns concrete CoreConnection; the interface has 9 methods vs ~60 on the 1,569-line impl that compat consumes directly. |
| 0007 Exceptions | Unchecked SQLSTATE-keyed tree | HOLDS | PgExceptions class-switch verified; notices never throw. |
| 0008 Buffers | Heap, bounded, pre-read caps | HOLDS | Caps enforced pre-read; shrink-on-idle real; plan text "default unlimited" is stale (1 GiB default). |
| 0009 TLS | Modes enforced; ssl=true = verify-full; binding policy | HOLDS (code) / AT RISK (tests) | All enforcement verified incl. downgrade and pre-handshake injection; mTLS/CRL/SNI/min-max/custom-context/expired-cert wholly untested. |
| 0010 Secrets | Clearable, zeroed, never logged | HOLDS except one clause VIOLATED | Zeroing on all auth paths verified; "clear outbound auth buffers after flush" is not done (PgWriteBuffer.reset). |
| 0011 Types | Forced+verified defaults; conservative binary; cache invalidation | HOLDS | Mechanism implemented as written; caveats = U+FFFD substitution and numeric-NaN binary; "conservative binary" has quietly become broad binary for built-ins (within the letter). |
| 0012 Prepared statements | OID+search_path keying, threshold, transparent 0A000 | AT RISK | Keying/promotion/eviction verified; 0A000-in-failed-txn, DEALLOCATE ALL, zero 0A000 test coverage, count-based (not size-based) budget. |
| 0013 Poolers | Pooler-compatible mode | HOLDS | QueryMode SIMPLE/UNNAMED_ONLY disable the cache; six PgBouncer ITs. |
| 0014 Batch array rewrite | Opt-in, strict shape gating | HOLDS | InsertShape declines RETURNING/ON CONFLICT/casts; failure path clears the batch. |
| 0015 URL scheme | jdbc:pg: canonical; arbitrated legacy claim | HOLDS | auto/never/always verified; duplicate-driver fail-fast in compat; nit: unknown policy value silently falls back to auto. |
| 0016 Multi-values rewrite | Faithful reWriteBatchedInserts twin | HOLDS | Property repointed; 65535-param chunking verified. |

## 6. What is left to do

### (a) To honestly reach the MVP cut line (code is done; verification is not)

1. Stand up hosted CI and get one green run (unblocks N1/N2 exit criteria;
   everything else below gains a safety net). Depends on: a GitHub remote.
2. Fix High findings 2-4 (timer I/O offload; getObject mapping;
   IAE-to-SQLException) -- small, high-blast-radius.
3. Close the untested-shipped surfaces: DBMD catalog ITs, PgSimpleDataSource
   functional test, targetServerType unit tests against the mock server, one
   expired-cert TLS negative.
4. Zero the auth write buffer (finding 6) and add `@Isolated` to PgDriverTest.

### (b) To pgjdbc drop-in parity (N4)

1. Work the 178-class exclusion list cluster by cluster (test/jdbc2 first: 51
   classes); each newly-compiling suite converts "unknown" into pass/fail
   signal. The compat-suites harness and gate already exist -- wire them into
   the N4 exit criterion explicitly.
2. Behavior parity items surfaced here, in order: getObject temporal mapping
   (shared with (a)); Calendar variants; LO-backed Blob/Clob; multi-result
   getMoreResults (the one silent-data-loss shape left); statement-scoped
   warnings; PSQLException subtypes for the global factory; maxRows on
   scrollable; remaining PGConnection stubs (addDataType, prepareThreshold,
   defaultFetchSize); escapeSyntaxCallMode; scs=off handling decision (track
   ParameterStatus or document refusal).
3. Fix the "drop-in" wording in compat pom/module-info (tracked A9-F6) until
   the above lands.

### (c) To the "best driver" bar (N5-N7)

1. Encode-side allocation, in identified-site order: statement-held
   parameter-resolution arrays (ParameterEncoder.java:59,164-185);
   write-through temporal text encoders (TemporalCodecs has no encodeTextTo
   overrides -- prime suspect for insert at 259% of pgjdbc allocation);
   per-execute Bind/stream/row churn; cached rewrite templates. These mutate
   still-private surfaces -- land before any API freeze.
2. JMH micro-harness (genuinely absent) + refresh the N5 narrative to current
   numbers.
3. Pre-1.0 API lockdown: promote a real interface over CoreConnection (or
   bless the class and split it internally); unweld protocol types from the
   public surface (wrap the cancel key; rethink the codec SPI's
   PgWriteBuffer/ByteSlice exposure); add a debug-mode epoch check on
   Row/ByteSlice before pooling work makes flyweight bugs likelier.
4. N6 observability and N7 release engineering as planned (nothing exists yet;
   correctly tracked).
5. Grow the wire corpus with real libpq/Wireshark captures (extended-query,
   COPY, SASL, proxy) -- the last honest gap in ADR-0003.

## 7. Recommended plan edits (docs/plans/overall.md)

- Flip to [x]: **N1.14** (fixed at CoreConnection.java:716-746, commit
  daccd44) and **N1.16/A9-F3** (fixed at CoreConnection.java:516-523, commit
  cac907c); correct docs/follow-up.md:174-177 which still says N1.14 "remains
  deferred".
- Fold **analysis-010 and analysis-011** into the plan the way rounds 4-7 were
  folded in; they are currently invisible, which is the root cause of most
  staleness.
- **N4.3**: mark cancelQuery done (PgConnectionImpl.java:220).
- Delete stale "still open" notes at **C23.11** (endOfFirstStatement landed),
  **C23.13** (parameterBatch finally-clear landed), **C23.16**
  (setArray/createArrayOf landed).
- Correct "default unlimited" at **C1.3/C4.5** and ADR-0008 text: the default
  max-message cap is 1 GiB.
- Fix test-kind labels: **C5.7** and **C6.2** are (unit), not (it); either add
  the ITs or amend.
- **C7.2/C7.3**: add explicit open sub-items for the expired-cert negative and
  the mTLS/CRL/SNI/min-max/custom-context tests instead of a prose gap note
  under a checked box.
- **C23.5/C23.12**: add open sub-items for PgSimpleDataSource functional tests
  and DBMD catalog ITs; fix the false javadoc in PgDatabaseMetaDataTest.
- **C11.4**: note that windowed batch pipelining (N5.2) implements roughly
  half of it.
- **N5.1**: cite benchmark run 006 / scratch 20260708 (default batch-insert
  numbers have flipped in places).
- **N4/N5.6**: reference the compat-suites/pgjdbc harness and its baseline
  gate as the N4 exit-criterion mechanism; add "exclusion count" as the
  tracked N4 metric (currently 178).
- ADR-0012: amend "memory budget by SQL text + metadata size" to describe the
  shipped entry-count LRU, or add the size budget as an open item.

## 8. Open questions

1. **Where will CI actually run?** The workflow assumes GitHub Actions; the
   remote is a LAN host. Resolution: one green hosted run (or a self-hosted
   runner decision recorded in the plan).
2. **Does ongres scram-client 3.4 copy or retain the password char[]?**
   Resolution: read the library source or add a heap-inspection test; document
   either way.
3. **How much of the 178-class exclusion list is N4-blocking vs out-of-scope**
   (ssl/replication/xa clusters may be deliberate)? Resolution: annotate the
   exclusion list by deferral status so the N4 metric counts only in-scope
   classes.
4. **Did the PgBouncer ITs and PG17+-gated tests run in the local IT pass?**
   The suite reported 0 skipped, which implies yes, but the log does not name
   the provisioned image; worth confirming which `pg.it.image` the default
   resolves to.
5. **Does PostgreSQL accept "+10000-01-01" date text?** (Sub-case of finding
   20, PLAUSIBLE.) Resolution: one IT binding a >4-digit-year LocalDate.
6. **Are the trust-material code paths (mTLS, CRL) actually correct?**
   Untestable claim today; only tests resolve it -- treat as unknown, not as
   done.

---

Bottom line: the codebase largely deserves its plan's confidence -- the wire
core is excellent, the hygiene is rare, and the performance architecture is a
real advantage over pgjdbc. The honest gaps are (1) nothing has ever been
verified by automation, (2) a small cluster of concurrency/timeout and
JDBC-boundary bugs listed above, and (3) drop-in parity is measured against
only the shallow subset of pgjdbc's suite. Fix CI first; everything else on
this list becomes cheaper the day it exists.
