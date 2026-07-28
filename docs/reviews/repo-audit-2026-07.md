# Repository audit: security, docs, architecture and performance (2026-07)

Read-only audit of `pg-java` (Maven artifacts `postgresql-client-*`, root package
`org.postgresql.client`) across three axes: security posture, documentation
consistency, and architecture/performance. No code was changed. The
highest-severity findings were spot-verified against source; file:line citations
are given throughout.

## Headline

The engineering substrate is excellent and the security *mechanisms* are strong,
but the security *defaults* are libpq's, not a security-first driver's. An
unconfigured connection is opportunistically encrypted, will silently fall back
to plaintext, and at audit time could leak credentials on a retry path (both
since closed: the retry leak by d9f08c2 (H-2), and the disclosure itself by
the ADR-0009 credential gate (H-1), with the transport default staying libpq
parity). Separately there is one
high-severity correctness race and one high-severity JDBC hot-path performance
bug. The docs are high quality, but their un-enforced summary sections have
drifted from the code.

Severity legend: High = fix before any "secure by default" or 1.0 claim;
Med = notable gap; Low = hardening / cleanup.

**State (2026-07-28): closed.** Every finding has been worked -- see the DONE /
DEFERRED / REJECTED markers inline, each with the commit that did it. The four
that were product decisions rather than fixes (H-1, M-2, M-3, and the
`PgPassFile`/`PgServiceFile` call) were decided by the maintainer and are
recorded, with their reasoning and measured cost, in
[security-default-decisions-2026-07.md](security-default-decisions-2026-07.md).

## Re-verification (2026-07-28)

Re-checked against a later HEAD after a rebase that landed the N7.3 API-lockdown,
N3.9-N3.11 JDBC-breadth, N5.7 performance, and compat ResultSet-rewrite work.
Every substantive finding below still holds; the intervening commits touched
several of the cited files but fixed none of the issues. Notes: the eight
orphaned `pg-java-*` directories were removed (hygiene item done); MockServer
coverage is now 28/162 core files (still 0 in jdbc/compat); the ADR-0020 status
and the `overall.md` compat-number contradiction have drifted further, not
closer. Line numbers below reflect the current tree.

## What the repo does well (preserve these)

- **No SQL string interpolation anywhere.** SIMPLE mode with parameters is
  rejected (`CoreConnection.java:255`); batch rewrites are placeholder-only by
  construction (`InsertMultiValuesRewriter`, `ValuesTemplate.java:15`); GUCs go
  through `set_config($1)`. This removes an entire injection CVE class.
- **Untrusted-bytes discipline is the strongest area.** Length prefixes are
  validated before allocation, with `long` overflow guards; no allocation is ever
  sized from a declared length (`FrameReader.java:172-205`), and fuzz tests cover
  the exact over-allocation cases.
- **Virtual-thread I/O discipline is real and statically enforced.**
  `synchronized` is absent from shipped code except one `DriverManager` call,
  gated by `NoSynchronizedSourcePolicyTest`. A single `ReentrantLock` guards the
  write path.
- **Secret hygiene:** `char[]`-backed `Secret`, zeroed in `finally` on failed
  logins; the encoder send-buffer is scrubbed after auth flushes
  (`WireChannel.java:117`).
- **Real channel binding, real `require_auth`, SCRAM delegated to a vetted
  library** rather than hand-rolled crypto.
- **Zero-copy read path, buffer pooling with idle shrink, honest streaming**
  (ADR-0005). JMH shows 0 B/op framing; macro benchmarks land at 97-112% of
  pgjdbc, and the claimed optimizations are present in code.
- **ADR discipline:** 22 ADRs, amendments used instead of edits, self-corrections
  recorded. `docs/follow-up.md` and the test-enforced `docs/api-surface.md` are
  accurate to the day.

## Security findings

### High

- **H-1 Trust-by-default TLS.** DONE (6a06215, 2d67cd0, tests aa9ca2d/0d0edd1,
  ADR-0009 amended), by gating the credential rather than flipping the
  transport: the driver refuses to send a cleartext or MD5 credential over an
  unencrypted channel, which is the disclosure this finding is about, while
  `sslmode` stays at libpq parity. See
  `docs/reviews/security-default-decisions-2026-07.md` for why, and for the
  measured cost (every pre-14 server, and PgBouncer, needs the opt-out; 14+ with
  SCRAM is untouched). `PgConnectionConfig.java:276` defaults to
  `PREFER`: TLS is attempted, any certificate is accepted
  (`TlsContexts.java:59`), and a server `N` answer triggers a silent plaintext
  reconnect. `require_auth` is unset, so cleartext auth is on the table. This is
  libpq parity and is documented, but it contradicts the "most secure" goal. Note
  that a prior internal review flagged ADR-0009 as AT RISK for exactly this, and
  it was closed by amending the ADR to bless `prefer` rather than by changing the
  default.
- **H-2 Plaintext retry after auth/startup failure leaks credentials.** DONE
  (d9f08c2, test 9037311).
  `PgConnections.java:219` catches *any* `RuntimeException` from the full TLS
  attempt (including `PgAuthenticationException` and injected FATAL errors) and,
  under the default `prefer`, reconnects in plaintext and re-sends the credential.
  libpq scopes its non-SSL retry to the SSL-negotiation failure. Fix: restrict the
  fallback to `SslDeclinedRetry` and pre-startup TLS-layer failures; the code
  already narrows `ProtocolVersionUnsupportedException` at `:212` -- extend that
  pattern. Verified against source.
- **H-3 SCRAM gs2 downgrade signal (the `y` flag) is lost.** DONE (ff43290,
  test e8b2ef6).
  `ScramMechanism.java:54,58`: when the driver decides not to use channel binding
  it strips `-PLUS` from the advertised list (`nonPlus`) and skips
  `.channelBinding(...)`, so the library emits gs2 flag `n` ("I do not support
  binding") where libpq emits `y` ("I support it; you did not offer it"). The `y`
  flag is what lets a genuine server detect a MITM that stripped the `-PLUS`
  offer. This bites under the default config whenever TLS is unvalidated
  (`sslmode=require`). `ScramMechanismDowngradeTest` asserts only the mechanism
  name, never the gs2 header, which is why it slipped through. Fix: always pass
  the full advertised list and call `.channelBinding(type, data)` when TLS binding
  data exists; add a test asserting the client-first gs2 header. Verified against
  source.

### Medium

- **M-1 `PGSSLMODE` env silently defeats explicit `ssl=true`.** DONE (aeb5b42,
  test 9fb9d45).
  `ConnectionStringParser.java:251,258`: `sslmode` is env-merged before the
  `sslmode == null` guard, so `ssl=true` with `PGSSLMODE=disable` connects
  cleartext, inverting documented precedence. One-line fix: guard on
  `params.get("sslmode") == null`. Verified against source.
- **M-2 Broad environment trust by default** (`PGSSLROOTCERT`, `PGSSLMODE`,
  `PGPASSWORD`, and more, `ConnectionStringParser.java:49,250,390-412`). A
  downgrade surface pgjdbc users do not have. Make `PG*` env reads opt-in.
  DONE (f4acbdf, 8bc697a, test 86a2345), resolved per layer rather than per
  variable. `ignoreEnvironment=true` drops the whole `PG*` environment in one
  step; core leaves it off (libpq parity), and the compat driver turns it on for
  every connection, which is not a hardening of pgjdbc but a *correction* -- the
  audit's "a surface pgjdbc users do not have" is exactly right, because pgjdbc
  reads no environment, so reading one was a divergence from the drop-in
  contract. Note the residue: a core or native-JDBC user still inherits the
  environment by default and now has a one-switch opt-out rather than a safe
  default. That is a deliberate libpq-parity choice, and it is the same call as
  H-1.
- **M-5 Dead URL redaction + raw password-bearing URL in an exception.** DONE
  (005ce31, test 51847cb). `BaseDataSource.setUrl` was the only site in the tree
  that put a caller URL into a message.
  `Redaction.redactUrl` is never called; `BaseDataSource.java:180` throws the raw
  URL. Redact URLs on every message/log path.
- **M-6 `gssEncMode=require` is warn-and-dropped** DONE (02a5692, test 164cdae).
  (`PgPropertyMappings.java:293`)
  -- the one compat drop that fails *open* (an app expecting GSSAPI encryption
  gets `prefer` semantics). Fail closed.
- **M-3 No revocation checking with the platform trust store**
  (`SslMaterials.java:54-70`). DONE (22ccc1d, test 747257f), by the decided
  route: `sslcrl` now works with the platform store instead of requiring
  `sslrootcert`. Still opt-in, and OCSP stays off (a responder outage would
  become an outage).

### Low (hardening)

- SCRAM iteration-count floor (~4096), `ScramMechanism.java`. REJECTED. The
  iteration count stretches a *low-entropy* password against offline attack; it
  buys nothing for a high-entropy secret, and a random or long generated password
  is perfectly safe at one iteration. `scram_iterations` is a server-side tuning
  knob (PostgreSQL 16+), so a floor in the client would refuse a legitimately
  configured server for no gain to the deployments that chose it deliberately.
- TLS 1.2 version floor by default, `SslMaterials.java:100-122`. DONE (5c2b981,
  test 8ce4428).
- Strict decoder for protocol strings (column names, error text, NOTIFY payloads
  currently decode leniently to U+FFFD), `PgReadBuffer.java:170`. DEFERRED, with
  the design in `docs/follow-up.md`: identifiers and diagnostics want opposite
  answers (an exact name matters; a mangled error message still beats replacing
  the server's error with a decode failure), so this is two methods, not one.
- Cap startup `ParameterStatus` accumulation, the notification queue and the
  notice/warning queue (`StartupOrchestrator.java:120`, `CoreConnection.java`)
  -- the only unbounded server-driven allocations left. DONE (441e430, 284b08c,
  test 410511e). This also closes R7's second half: the notice chain caps at
  65536 and the connection tracks what it dropped, so `warningsSince(count)`
  resolves a JDBC statement's marker against a truncated chain.
- `PgPassFile` / `PgServiceFile` are fully implemented but have zero call sites;
  migrants from libpq fall back to less-safe `PGPASSWORD`. Wire up or delete.
  `PgPassFile` DONE (b6d2020, test 11855b2), wired up behind an explicit opt-in
  (`passfile=<path>` or `usepassfile=true`) so no file is read by default, with
  libpq's permission check. `PgServiceFile` is still unwired: `service=<name>` is
  opt-in by construction (no service name, no file read), so it needs the same
  treatment but no policy decision -- tracked with the remaining follow-ups.
- `SocketFactories.java:25` initializes a named class before the assignability
  check, unlike the check-before-initialize pattern used elsewhere
  (`PgDriver.java:309`). DONE (30c9671, test 3c024a6).

## Architecture and performance findings

### High

- **R1 Connection busy-guard is a check-then-set race.** DONE (8da01e2,
  test 276bffb). `busy` is a plain
  `volatile boolean` (`CoreConnection.java:105`), checked in `requireIdle()`
  (`:1656`) then set separately per call site. Two threads misusing one connection
  can both pass the guard and interleave over the shared encoder/framer, producing
  silent wire corruption instead of a clean exception. Fix:
  `AtomicBoolean.compareAndSet` plus an owner-`Thread` field asserted on entry.
  Verified against source.
- **R7 O(N*M) warning-queue copy on every JDBC execute.** DONE (733b978,
  test 914dea7) for the per-execute copy: `PgConnection.warningCount()` is an
  O(1) counter maintained on append. The queue cap is not done; it needs drop
  accounting so the JDBC per-statement warning base stays correct, so it is
  folded into the Low hardening item below that caps the other server-driven
  queues rather than done piecemeal here -- since done there (441e430).
  `PgStatement.markExecutionStart()` (`PgStatement.java:91`) calls
  `core.warnings().size()`, and
  `warnings()` is `List.copyOf` over a `ConcurrentLinkedQueue`
  (`CoreConnection.java:1747`) -- a full O(N) copy discarded just to read a size.
  The queue is unbounded (a chatty `RAISE NOTICE` function grows it without
  limit), so cost compounds to O(N*M). Fix: a monotonic notice counter /
  `warningCount()`, and cap the queue.

### Medium

- **R8 / R9 (the tracked "1.3-2.5x pgjdbc on writes" residue).** DONE (R8:
  41832bd, bench c2a6e39, test 1f7ad8d; R9: f86b367, bench 3737bbc, test
  52fb5ea). R8 was fixed at the registry rather than by hoisting a `Codec[]`
  onto `SimpleRowMetadata`: an int-keyed OID table removes the box for every
  caller, not just the row path, and needs no cache invalidation. Measured:
  five-column row lookup 25.8 -> 8.8 ns/op and 48 -> 0 B/op; a text parameter
  64 -> 0 B/op with ns/op unchanged inside the error bars. See
  `docs/benchmarks/micro-bytes-per-op-003.md`.
- **R10 Protocol module hardcodes UTF-8** DONE (d3f969d, test f1ad0a6, ADR
  amendment a63bd72), by the audit's second option: the caveat is now documented
  in ADR-0011 and warned about at connect time when the negotiated encoding is
  not ASCII-compatible. Threading a `Charset` through the buffers is deferred in
  `docs/follow-up.md` with its scope, because it reaches the startup and SASL
  exchanges that run before the session encoding is known. for SQL text, identifiers, column names
  and error messages (`PgWriteBuffer.java:135,159`, `PgReadBuffer.java:172`). Safe
  only because `forceSessionDefaults` defaults true; the public opt-out silently
  mojibakes. Thread a `Charset` through the buffers, or document non-UTF8
  `client_encoding` as unsupported for identifiers/diagnostics.
- **R4 Unbounded outbound buffering in the atomic batch.** DONE (0026d6b, test
  8705b1f). `executeMultiStatementBatch` now refuses past a heap-scaled ceiling,
  before anything is sent, instead of growing the buffer until the JVM dies.
- **R14 Pipeline read-ahead.** NO CHANGE, deliberately. Unlike R4 this is not a
  driver-side decision to buffer: the rows accumulate because the caller chose
  not to read them, it is bounded per window, and ADR-0019 already carries it as
  a documented consequence with the remedy (read between sections). A cumulative
  cap would turn a sanctioned usage pattern into a hard failure; if one is ever
  wanted it belongs in `SizeLimits` (ADR-0008) as an explicit opt-in, next to the
  other buffered-row caps, not as a new default.
- **R2 Unix-socket read timeout becomes a permanent poll loop** DEFERRED. There
  is no local fix: the poll trades idle wakeups against read latency, and every
  alternative (a shared selector thread, a reader thread with a handoff queue, a
  readiness hint on the `Transport` SPI) is a transport redesign that touches
  ADR-0001. The three options are costed in `docs/follow-up.md`. Note the audit
  understates it: the same poll also adds up to 10 ms to any read with a timeout
  armed, which is the worse half.; an idle LISTEN
  connection over a unix socket wakes ~100x/s (`UnixSocketTransport.java:144`,
  `BackgroundListener.java:51`).
- **R13 / R19 Structure and test debt.** R19 DEFERRED with a plan in
  `docs/follow-up.md`: a test-jar splits the `org.postgresql.client.core.transport`
  package the main jar exports, and surefire patches test classes into the module
  under test, so the workable shape is a build-only testkit module plus
  `--add-reads` wiring. This session supplied the evidence for doing it: the OID 0
  regression (`116cbce`) broke every compat connection, passed the unit build, and
  surfaced only on the 9.1 integration leg. R13 (the `PipelineResultStream` /
  `PullResultStream` duplication) remains ADR-0019's own open follow-up. `PipelineResultStream` duplicates
  `PullResultStream` cursor mechanics. `MockServer` is used in 28/162 core test
  files and zero jdbc/compat files, so JDBC protocol behavior is Docker-gated only
  -- contradicting ADR-0003's "fast Docker-free feedback". Publish `MockServer` as
  a test-jar so the adapter modules can pin message sequences without Docker.
  (Unrelated: class-level test parallelism was since turned off in
  `junit-platform.properties` because surefire mis-filed reports; that closes the
  separate "unreported unit tests" follow-up, not this MockServer gap.)

## Documentation consistency findings

The rename to `org.postgresql.client` / `postgresql-client-*` was ~99% clean.
The failure mode is systematic: docs with a build-time enforcer stay true; prose
summary sections rot in proportion to their distance from the code that changes.

1. DONE (a1f6235). **`docs/graalvm-native-image.md:13,92`** -- the metadata path
   `org.postgresql.client/` must be `org.postgresql/` (the groupId). Line 92 is a
   copy-pasteable command that writes agent output where GraalVM never reads. The
   only wrong-command defect found.
2. DONE (af306b2), by renaming in code rather than weakening the ADR.
   **ADR-0022 system-property rename never happened.** The ADR is marked
   `Built: yes`, but `PgDriver.java:66,113` still use `pgjava.claimPostgresqlScheme`
   and `pgjava.jdbc.autoRegister`. Either rename in code (and update
   `ADR-0015:95,116`) or amend ADR-0022 to record the deferral and drop
   `Built: yes`.
3. DONE (0d66fa4, 94dd489). **ADR-0020 status trifecta.** `docs/adr/README.md`, `ADR-0020:3`, its
   section-187 date, plus `overall.md:362` `(Proposed)` and `:366-368` all lag the
   "fully implemented" reality.
4. DONE (94dd489, bcf0ada), by pointing the summaries at the one current
   measurement instead of restating it. **Stale snapshots contradict their own
   detail sections.**
   `compat-suites/pgjdbc/KNOWN-FAILURES.md` and `overall.md:485` show
   7096 -> 6599/443/54 against the real 7331 baseline at `overall.md:1113`; a
   third, newer figure (424 failures on 2026-07-28) at `overall.md:1120` now
   contradicts both, so the drift widened rather than closed.
   `overall.md:510-512` still says three CI jobs / pg14-18 where reality is 5 jobs
   / 9.1-18.
5. DONE (97ace11), by the "kept as record" route: the boxes were never
   maintained item by item, so each plan now states what happened and points at
   `overall.md` rather than being ticked wholesale from guesswork.
   **Side plans almost fully unticked though shipped:** `jdbc-bench-module.md`
   (38 open / 0 done while the module ships), `pgjdbc-wrapper.md` (84 / 8),
   `performance.md`. Tick them or mark "superseded, kept as record" (a pattern the
   repo already uses in `package-migration.md`).
6. DONE (ef3350e). **README / AGENTS gaps:** add `postgresql-client-bench-jmh` to the README
   module list; delete `README.md:76` ("names may still change", which contradicts
   ADR-0022); add `docs/api-surface.md` and the `ApiSurfaceManifestTest` rule to
   AGENTS.md's table and Definition of Done; the README has no JDBC URL example at
   all.
7. DONE (a320850). The scratch documents no longer exist to commit, so
   `docs/reviews/README.md` now carries a legend saying which tags resolve and
   which were unretained working notes; the tags stay in the source because each
   sits beside a comment that already gives the reasoning.
   **Unresolvable citations.** 19 source files and 6 docs cite
   `analysis-004/005/006` and `finding-2026-07-15`, which live only in gitignored
   `scratch/`. Commit them under `docs/reviews/` or excise the references; move
   `docs/cleanup-001.md` under `docs/reviews/`.
8. **Hygiene.** DONE. The eight orphaned `pg-java-*` directories (72 MB of stale
   `target/` output) had already been removed; `pgjdbc-wrapper.md:472` is fixed
   (ef3350e). `life-of-a-query.md` needed nothing: every file it cites exists
   under its current name (checked file by file), so that half had already been
   fixed by the intervening work.

## ADR-vs-code mismatches (net)

1. ADR-0012 promises a byte-budget statement cache; the code is count-only LRU.
   RESOLVED by amendment (ADR-0012), recording the gap and why it stays open.
2. ADR-0008 says defaults are unlimited; the code defaults to a 1 GiB message cap
   (code is safer; the ADR was not amended). RESOLVED by amendment (ADR-0008),
   which also records the outbound ceiling added for R4.
3. ADR-0003 overstates jdbc/compat MockServer coverage (see R19). Open, with
   R19: the honest fix is the testkit module, not softer ADR wording.
4. ADR-0011's `forceSessionDefaults(false)` opt-out relaxes value decoding, but
   silently also relaxes identifier/diagnostic encoding, which no ADR mentions
   (see R10). RESOLVED by the ADR-0011 amendment (a63bd72).
5. ADR-0019's `PipelineResultStream` consolidation follow-up is still open
   (self-declared). Left open: it is the ADR's own tracked item, and R13 is the
   same thing.
6. ADR-0009's "AT RISK" default was resolved by amending the ADR, not the code
   (see H-1). Still a maintainer decision; see H-1.

## Suggested remediation order

Per AGENTS.md, one logical change per commit; tests and doc/checkbox updates land
as separate commits from the code they accompany.

1. Security H-2, H-3, M-1 -- credential-leak and downgrade bugs, each with a test
   (H-3 needs a gs2-header assertion, H-2 a MITM-FATAL test). MockServer-driven,
   no Docker required.
2. R1 busy-guard CAS plus owner thread, with a concurrent-misuse test.
3. R7 warning-queue counter and cap, with a pin test.
4. H-1 TLS-default decision -- a maintainer call. If flipped to `verify-full`,
   update ADR-0009 and the compat/pooler docs in the same series.
5. Remaining security hardening and R8/R9, R10, R4/R14, each with the ADR
   amendment where code diverges from an ADR.
6. Documentation currency sweep as `docs:` commits.

Verification: `./mvnw -q -pl postgresql-client -am test` for core changes;
`./mvnw verify` for the gates; `./mvnw verify -Pintegration-tests` for the
TLS-default change (exercises `TlsNegativeMatrixIT`); re-run the JMH bytes/op
reference and one macro bench leg for R8/R9.
