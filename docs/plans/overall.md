# pg-java Implementation Plan

This is the master, step-by-step plan for building pg-java from nothing to a
full-featured, PostgreSQL-specific driver with a JDBC layer on top.

## How to use this document

- Every numbered item (C0.1, C1.1, N1.6, ...) is intended to be **one atomic
  commit**. A few items are genuinely large and are tagged **(epic)**: they
  subdivide into several commits in practice.
- Items are ordered so each builds on the ones before it. Within a phase, some
  items are independent and can be reordered or parallelized; cross-phase order
  is mostly load-bearing.
- Test annotations: `(no tests)` scaffolding/decision/config only; `(unit)`
  pure unit tests, no server required; `(it)` integration tests against a real
  PostgreSQL (Testcontainers).
- Checkboxes track progress. Update them as commits land. Completed items keep
  only a short note; the full history lives in git.
- Detailed rationale for several deferred items lives in `docs/follow-up.md`;
  this plan is the index of record for what is open.
- "Leverage" means we may take a well-scoped third-party dependency (e.g. the
  ongres SCRAM library, as pgjdbc does) rather than reimplement. The **core
  protocol and executor are implemented clean**, with minimal dependencies.

## Guiding principles

1. **PostgreSQL-first, but JDBC-aware.** Model the real wire protocol and server
   semantics. Do not contort the core API to fit JDBC; but where a core API shape
   would force JDBC into buffering or background threads, let that lesson inform
   the core shape early (see the pull-first result API, ADR-0005). The native API
   is the product; JDBC is a layer on top.
2. **Sans-I/O codecs (not a sans-I/O state machine).** Message framing and
   encode/decode are pure and operate on in-memory buffers; they never touch a
   socket and are unit-testable without a server. Connection *orchestration* (the
   auth handshake, query lifecycle, extended-protocol sequencing, async-message
   handling) is ordinary blocking code in core that explicitly tracks protocol
   state, driven by a `Transport`. No async API is planned (virtual threads make
   it unnecessary); see ADR-0001.
3. **Strict layering.** `postgresql-client-jdbc` -> `postgresql-client` -> `postgresql-client-protocol`.
   No reverse or cyclic dependencies. JDBC types (`java.sql.*`) never leak below
   the JDBC module. Optional integrations (JSON, OpenTelemetry, Micrometer) live
   in their own side modules, never in core. A build-time guard now pins the
   layering so it cannot silently regress.
4. **Minimal dependencies.** `postgresql-client-protocol` stays dependency-free (verified:
   it compiles against an empty classpath). `postgresql-client` takes only carefully
   chosen runtime deps (SCRAM, and SLF4J as the logging API). Dependency licenses
   must be compatible with the PostgreSQL License (verified in Phase 0).
5. **Streaming, pull-first.** The fundamental query primitive is a pull-based
   cursor that advances one row at a time and never buffers the whole result set.
   Callback (`forEach`), `map`, `collect`, exactly-one, etc. are adapters built
   on top. The JDBC layer *defaults* to materializing results (raw bytes, lazy
   decode) for pgjdbc parity; streaming stays the core primitive and the JDBC
   opt-in. See ADR-0005.
6. **Secrets are clearable at our boundaries; never logged.** Core APIs accept
   clearable secrets (`char[]`/`byte[]`/suppliers). The JDBC boundary, where a
   `String` password is often unavoidable, converts to a clearable form as early
   as possible and redacts password-bearing URLs. Driver-owned copies are
   cleared after use; outbound auth buffers are scrubbed after flush. We make no
   promise that the Java heap never transiently contains a password. Nothing is
   ever logged that reveals a secret. See ADR-0010.
7. **Server bytes are untrusted.** Decoders never crash or over-allocate on
   malformed input; oversized payloads are rejected pre-read against the
   configurable message cap (default 1 GiB). The protocol layer is fuzzed.
8. **Fidelity in errors.** Surface full PostgreSQL error/notice fields
   (SQLSTATE, severity, message, detail, hint, position, schema/table/column,
   constraint, file/line/routine).
9. **Secure modes are first-class.** TLS, channel binding, hostname verification,
   and downgrade protection are first-class and safe when selected. The shipped
   *default* remains libpq-compatible opportunistic TLS (`sslmode=prefer`, no
   validation, silent plaintext fallback) unless the caller opts into a verify
   mode, but a cleartext or MD5 credential is refused over an unencrypted
   channel unless explicitly allowed (the ADR-0009 credential gate); the opt-in
   strict profile is N2.13.
10. **Plaintext ASCII only** in all source, docs, comments, and commit messages.

## Architectural decisions (ADRs)

Full texts live in `docs/adr/`. Summaries below; still-live caveats are noted
inline.

### ADR-0001: I/O and concurrency model

**Decision: codecs-only sans-I/O + a pluggable blocking transport, no Netty,
virtual-thread friendly. No async/reactive API.**

- The **codecs** (framing, message encode/decode) are sans-I/O and pure in
  `postgresql-client-protocol`. The **orchestration** is ordinary blocking code in
  `postgresql-client` on a `Transport`; it is not a pure state machine, though it
  explicitly tracks protocol state.
- **Virtual-thread friendly, not virtual-thread powered.** In normal use the
  caller's thread blocks in driver calls. On Java 21+ that thread may be virtual;
  the driver must not pin it. Discipline (required throughout): never hold a
  `synchronized` monitor across a blocking I/O call; use `ReentrantLock`. Avoid
  thread-locals for per-call state on hot paths. `VirtualThreadPinningIT`
  asserts non-pinning via JFR.
- **Scaling honesty.** Virtual threads remove client-side *thread* cost; they do
  not remove per-connection socket/buffer memory, and they do nothing about
  server-side connection limits and per-session cost, which are the real ceiling
  on database connection counts.
- **No async/reactive API, no Netty / NIO event loop.** A non-blocking API would
  be a second code path for no real benefit here.

### ADR-0002: Module boundaries and dependency policy

- `postgresql-client-protocol`: pure wire codecs + framing. No orchestration, no I/O, no
  JDBC, zero runtime dependencies.
- `postgresql-client`: transport, orchestration, authentication, type system,
  executor, public native API, connection lifecycle (no built-in pool). Runtime
  deps limited to SCRAM (ongres) and the SLF4J API.
- `postgresql-client-jdbc`: `java.sql.*` implemented on `postgresql-client`, including the SQL
  rewrite/parse layer.
- Optional side modules (not core): JSON adapters, OpenTelemetry/Micrometer
  metrics-and-tracing bindings.
- Logging via the SLF4J API only (no bundled binding). The protocol module stays
  log-free.
- Caveat (pre-1.0, tracked under N7.3): core `requires transitive` protocol and
  the codec SPI exposes `PgWriteBuffer`/`ByteSlice`, so protocol types ride on
  the public surface. Decide whether to bless or unweld before the API freeze.

### ADR-0003: Testing strategy

- Unit tests (JUnit 5) in each module; protocol/orchestration tests use in-memory
  transports and golden fixtures. The fixtures are currently **spec-derived**
  (encoder-independent, hand-built from the message-format spec); a
  capture-based libpq/Wireshark corpus remains aspirational (N7.3).
- A **programmable mock PostgreSQL server** (test-only) drives auth edge cases,
  protocol-version negotiation, protocol violations, and server-closes-mid-query.
- Integration tests use Testcontainers + a PostgreSQL image via the Failsafe
  plugin in a dedicated profile (a normal `mvn test` does not require Docker).
- **Negative TLS matrix** is first-class (coverage gaps tracked in N1.18).
- **Differential testing** vs pgjdbc runs through the `compat-suites/` harnesses
  (pgjdbc's own suite, Hibernate's suite; see N4.7).
- A **PostgreSQL version matrix** in CI: 18/17/16/15/14 plus a PgBouncer
  transaction-pooling job (N1.6).
- Decoders get fuzz/property tests; a load test asserts no virtual-thread pinning.

### ADR-0004: Compatibility contract (versions, protocol, defaults)

- **Supported servers:** the **maintained matrix** -- exercised on every CI build
  -- is majors 18/17/16/15/14, plus optional dev/beta. Beyond that the driver is
  **capability-gated down to PostgreSQL 9.1**: version-dependent behavior checks
  a capability set and the IT harnesses skip features an older server lacks via
  `assumeServerAtLeast`, so the suite runs green against any 9.1-18 image driven
  through `scripts/run-integration-matrix.sh` (verified on demand; not in the
  default CI matrix). 9.0 and 8.4 are deferred -- no official Docker images ship
  for them.
- **Protocol version policy (default 3.0):** `protocolVersion=3.0` is the
  default (libpq parity; some middleware rejects unknown minors rather than
  negotiate down). `latest` opts into requesting 3.2 with
  `NegotiateProtocolVersion` fallback; `3.2` targets direct PG18+. The decoder
  always supports variable-length `BackendKeyData` (4..256 bytes in 3.2; the
  lower bound is enforced at decode, the upper bound deliberately left open so
  opaque middleware keys round-trip). Cancellation sends the key form matching
  the **negotiated** protocol; unknown keys are preserved as raw bytes.
- **Compatibility levels are explicit choices, not accidents:** where libpq and
  pgjdbc differ (notably the meaning of `ssl=true`, ADR-0009), we pick the safer
  behavior and document the divergence.
- **Capability gating.** Version-dependent features (SCRAM PG10+, multirange and
  numeric `Infinity` PG14+, `MERGE` tag PG15+, `sslnegotiation=direct` PG17+,
  protocol 3.2 PG18+) check a capability set derived from `server_version` and
  `ParameterStatus`. Built-in type OIDs are global; user-defined type OIDs are
  **per-database** and never cached globally.
- **Out-of-scope auth:** GSSAPI/Kerberos, SSPI, and OAUTHBEARER. The protocol
  still decodes their request messages so an unsupported mechanism fails with a
  clear "unsupported authentication mechanism" error, not a protocol violation.

### ADR-0005: Pull-first streaming result model

**Decision: the lowest-level query primitive is a pull-based cursor; callbacks
and aggregates are adapters on top.**

```
PgResultStream rs = connection.execute(sql, params);
while (rs.next()) {
    Row row = rs.currentRow();   // transient: valid until the next next()
}
rs.close();   // or auto-closed when fully drained
```

- `next()` advances by reading exactly enough off the wire to produce the next
  row; the full result set is never buffered in core. The `Row` is transient
  (may reuse backing buffers) and is valid only until the following `next()`.
- **Connection-busy contract:** while a result stream is open the connection is
  busy; the application must drain or `close()` it before issuing the next
  query. `close()` drains/discards remaining rows and restores the connection
  to a clean, reusable state. Note: a mid-stream server error surfaces on
  `next()` when the consumer is still reading; a trailing error captured while
  `close()` drains is thrown by `close()` itself after the connection is
  released -- errors are never silently lost (analysis-004 F1).
- **Adapters built on the cursor:** `forEach(RowConsumer)`, `map`, `collect`,
  exactly-one / at-most-one, `count`.
- **JDBC materialization (2026-07-09/10 amendment).** The JDBC layer's default
  result set (fetchSize=0, forward-only) **materializes** the whole result at
  execute time as raw row bytes with per-getter lazy decode, matching pgjdbc's
  default behavior (interleaved statements on one connection, results survive
  the statement). `fetchSize > 0` outside autocommit streams through a portal,
  matching pgjdbc's cursor-mode rule; transaction boundaries close open
  streaming cursors. Recorded in ADR-0005's Amendments section (N1.20, 2026-07-16).
- **Scope boundary (large rows vs large result sets).** A single enormous value
  is still materialized by its codec; the message cap (ADR-0008) bounds it.
  LOB-style single-value streaming is an open question (N8.3).

### ADR-0006: Public native API design

- Design the surface as a deliberate unit: the connection/client type,
  configuration entry point and builder, the pull `PgResultStream`/`Row`, result
  summary, and the exception tree, defined as interfaces first.
- Names read naturally for PostgreSQL users and do not mirror JDBC. Blocking
  signatures; no async anticipation (ADR-0001).
- Caveat (pre-1.0, tracked under N7.3): the concrete `CoreConnection` class has
  become the de facto public API (the `PgConnection` interface is a small
  vestige). Promote a real interface or bless the class before the API freeze.

### ADR-0007: Exception and warning model

- **Unchecked is a deliberate product choice**: `PgException` (unchecked) root
  carrying full PostgreSQL error fields; subtypes derived from the SQLSTATE
  class (connection, integrity-constraint, syntax, transaction-rollback,
  insufficient-resources, etc.) so callers branch without string matching.
  Connection/config/TLS/auth failures get dedicated subtypes.
- Notices and `SQLWarning`-equivalents are a separate non-fatal channel delivered
  via the event SPI; they never throw.
- The JDBC layer maps `PgException` to the appropriate `SQLException` subtype;
  a pluggable factory seam lets the compat layer substitute `PSQLException`
  (installed per-connect, not JVM-global).

### ADR-0008: Buffer and memory management

- Per-connection read/write buffers are heap `byte[]`/`ByteBuffer` (not direct);
  sizing and growth are bounded and configurable, and both buffers shrink on
  idle after a large message.
- **Two-tier bounding:** the **message-length cap is the pre-read allocation
  guard** -- the length prefix is checked before any buffer grows (default
  1 GiB; `UNLIMITED` is an explicit opt-in). The **optional per-value cap is a
  fail-fast policy check** applied as each column is exposed; values are
  zero-copy slices of the already-capped frame, so no second pre-read guard is
  needed. Per-value cap defaults to unlimited.

### ADR-0009: TLS and transport security

- **`sslmode`** spectrum: disable, allow, prefer, require, verify-ca,
  verify-full (with the prefer/allow reconnect dance).
- **`ssl=true` semantics:** validate certificate AND hostname (pgjdbc behavior),
  not libpq's non-validating default for that spelling.
- **Direct TLS:** `sslnegotiation=direct` (PG17+), permitted only with
  `sslmode=require` or stronger.
- **Trust material:** system trust store or local CA file; client cert/key for
  mutual TLS; CRL support; SNI on by default; configurable TLS min/max version;
  a hook for a custom `SSLContext`/`SSLSocketFactory`.
- **Channel binding:** `channelBinding` disable/prefer/require; `require`
  refuses non-PLUS SCRAM (downgrade protection) and requires TLS, using
  `tls-server-end-point`.
- **`require_auth`-style policy:** require or reject specific authentication
  methods (e.g. forbid cleartext/MD5).
- **Shipped default posture (decided; 2026-07-28 amendment):**
  `sslmode=prefer` with a non-validating trust manager and silent plaintext
  fallback; `require` encrypts but does NOT authenticate the server. WARNs fire
  when a session ends up unauthenticated. The credential is gated instead of
  the transport: cleartext/MD5 auth over an unencrypted channel is refused
  unless `allowUnencryptedPasswordAuth=true` (the compat layer sets it to keep
  pgjdbc's posture); an opt-in strict `secure` profile is N2.13.

### ADR-0010: Secret-handling boundary

- Core APIs accept clearable secrets (`char[]`/`byte[]`/`Supplier`), zero
  driver-owned copies after use, and scrub outbound auth buffers after flush.
- The JDBC boundary, where `String` passwords arrive via `Properties`/URL,
  converts to a clearable form as early as possible; password-bearing URLs are
  redacted in logs and `toString`.
- We make no promise that the Java heap never transiently holds a password; we
  minimize lifetime and exposure.

### ADR-0011: Type-system strategy

- **Force safe session defaults by default:** `client_encoding=UTF8`,
  `DateStyle=ISO`, `IntervalStyle=iso_8601` (opt-out available); verify via
  `ParameterStatus`, re-assert with a post-auth `SET` if needed; refuse
  `standard_conforming_strings=off` at connect (the SQL lexer assumes standard
  strings).
- **Conservative binary policy:** binary format only for stable built-in types
  (in practice this now covers most built-in scalars, numeric, and arrays of
  binary-capable elements); text fallback for complex/user-defined types.
  timetz/interval/timestamptz deliberately stay text.
- **typmod handling**; **unknown parameter typing** (untyped nulls, `setString`
  policy); domain/enum/composite arrays.
- **Type-cache invalidation:** same-connection DROP/ALTER TYPE/DOMAIN and any
  DISCARD clear the cache; `reset()` and `CoreConnection.invalidateTypes()`
  cover DDL the driver cannot observe (another connection altering a type in
  place). Caveat: still open is fail-loudly charset decoding (N1.19) --
  undecodable server bytes currently become U+FFFD.

### ADR-0012: Prepared statement and query-mode policy

- **Query mode** knob (preferQueryMode-style): simple, extended,
  extended-for-prepared-only, or unnamed-only. SIMPLE/UNNAMED_ONLY deliberately
  disable the statement cache for pooler compatibility.
- **prepareThreshold:** promote to a named server statement after N executions
  (default 5, configurable, 0 disables); unnamed-statement fast path.
- **Cache:** per-connection LRU keyed by **SQL + search_path + declared
  parameter-type OIDs**; the same OID vector is declared in the promoted
  `Parse`, so typing is identical below and above the threshold. The budget is
  an **entry-count LRU** (`preparedStatementCacheQueries`, default 256), a
  deliberate simplification of the ADR's byte-budget wording.
- **Failure semantics:** transparent re-prepare on 0A000 (skipped inside an
  already-failed transaction so the original error is not masked); app-issued
  `DEALLOCATE ALL` is detected and invalidates the cache; a busy-time
  deallocation is queued and flushed at the next idle boundary.

### ADR-0013: Pooler and proxy compatibility

- Real deployments include PgBouncer (transaction pooling), RDS-Proxy-style
  systems, and protocol-aware middleware; these break assumptions about
  server-side session state.
- A **pooler-compatible mode** exists (unnamed-only / simple-query modes,
  disable the named-statement cache); PgBouncer transaction-pooling ITs
  exercise it. Note: pooled logical handles do not reset session state between
  handles (pgjdbc-parity contract; documented, not "fixed").

### ADR-0014: Batch execution via array-parameter rewrite (Accepted, landed)

- Collapse a qualifying INSERT batch into **one** execution whose parameters are
  PostgreSQL arrays (multi-arg `unnest`), opt-in via `rewriteBatchUsingArrays`,
  gated on server support (9.4+). Non-qualifying batches fall back unchanged.

### ADR-0015: JDBC URL scheme ownership and driver arbitration (Accepted, landed)

- The native driver owns the canonical `jdbc:pg:` scheme and claims the legacy
  `jdbc:postgresql:` scheme only via per-connect `claimPostgresqlScheme`
  arbitration (`auto` yields to a registered `org.postgresql.Driver` with a
  one-shot WARN; `never`/`always` override). `PgDriver` gained
  `register()`/`deregister()` and an auto-register opt-out; the compat shim
  fails fast when a real pgjdbc is co-present.

### ADR-0016: Batch execution via multi-row VALUES rewrite (Accepted, landed)

- A pgjdbc-`reWriteBatchedInserts`-style rewrite that folds a batched INSERT
  into multi-row `VALUES` lists (complementing ADR-0014's array rewrite; the
  compat driver maps pgjdbc's property name onto it). See
  `docs/adr/ADR-0016-batch-multi-values-rewrite.md`.

### ADR-0017: JSON value type and binding (Accepted, NOT yet implemented)

- A dependency-free `PgJson` marker type + text-only codec so json/jsonb values
  are distinguishable from `varchar` and bind with the correct OID without a
  SQL cast; opt-in, defaults unchanged; `Row.getJson(col)` convenience; a
  Jackson/Gson binding stays out-of-core. Implementation tracked under N6.6.

### ADR-0018: Composite type mapping to Java records (Accepted, NOT yet implemented)

- Opt-in mapping of composites to Java `record`s and enums to Java `enum`s
  (`registerComposite("schema.type", MyRecord.class)`), layered on the existing
  type cache and per-field codecs; defaults unchanged. Implementation tracked
  under N6.3.

### ADR-0019: General pipelining API (Accepted, landed)

- `PgPipeline`: queue extended-protocol statements without waiting, explicit
  `sync()` error boundaries, results read strictly in queue order; blocking and
  virtual-thread friendly, no futures. Results are buffered per handle (not
  streamed) to avoid the pipelining write-write deadlock; fetch-size/portal
  suspension, COPY, and multi-statement SQL are out of scope in this version.

### ADR-0020: Core public API surface and stability tiers (Accepted, landed)

- "Exported" and "supported" became different things: an explicit, tiered
  (Stable/Experimental/Internal) allowlist in `docs/api-surface.md`, enforced by
  JPMS internal packages, qualified exports, and `ApiSurfaceManifestTest`.
  Behavioral surface is interface-backed, implementations package-private.
  Landed as the pre-1.0 API lockdown (N7.3); the binary-compatibility gate the
  ADR also asks for waits on a first release to diff against (N7.1). See the
  ADR's Implementation status for the two corrections building it produced.

### ADR-0021: Single-Sync execution of the multi-row VALUES batch chunks (Accepted, landed)

- The compat multi-values rewrite buffers a whole row-free batch and flushes it
  at one `Sync`, resolving each chunk while idle but encoding values
  write-through into the outbound buffer. Strictly all-or-nothing; recovered the
  allocation the materialized version cost (run 013).

### ADR-0022: Package root, module names, and Maven coordinates (Accepted, landed)

- Everything ships under `org.postgresql.client`, one segment per module, with
  groupId `org.postgresql` and `postgresql-client*` artifacts. `org.postgresql.core`
  and `.jdbc` are unavailable because real pgjdbc exports them and a split package
  is a JPMS resolution error regardless of namespace ownership. Core sits under
  `.core`; promoting the public API to the root is deferred to N7.3.

## Milestones

- **M0 Protocol skeleton:** frame codec, core messages, fuzzing. (Phases 1-3)
- **M1 Earliest end-to-end:** trust auth + simple `SELECT 1` + text row via the
  pull stream, over plaintext. (through Phase 6)
- **M2 Secure connect:** TLS, SCRAM, channel binding, the auth matrix. (Phases
  7-8)
- **M3 Usable core:** common codecs, the full pull-stream API, transactions,
  cancellation. (Phases 9, 10, 13, 14)
- **M4 Parameterized queries:** extended protocol, parameter typing, portals,
  fetch size, prepared statements + cache. (Phases 11-12)
- **M5 JDBC walking skeleton:** Driver, Connection, Statement, the SQL rewrite
  layer, PreparedStatement, forward-only ResultSet. (early Phase 23)
- **M6 Production JDBC:** timeouts, metadata basics, generated keys, batching,
  pooler compatibility. (Phases 15-16, mid Phase 23)
- **M7 Advanced PostgreSQL:** COPY, LISTEN/NOTIFY, arrays/ranges/json, large
  objects. (Phases 17-21, late Phase 23)
- **M8 Release hardening:** benchmarks, docs, CI matrix, reproducible releases.
  (Phase 24)

The milestones above (M0-M8) describe the build-out to a usable, hardened driver.
The path from there to **best-in-class** (faster, smarter, easier, cleaner than
pgjdbc) is sequenced as N1-N8, detailed in "Post-MVP milestones" below:

- **N1 Correct and trustworthy:** close the contract-fidelity bugs; stand up CI;
  commit the non-pinning test. (trust before everything else)
- **N2 Secure by default, for real:** reconcile TLS defaults with ADR-0009; cap the
  protocol accumulation buffer; finish secret zeroing.
- **N3 Feature-complete for mainstream apps:** array/range/interval param binding,
  binary results, full metadata, the JDBC type cluster, conformance suite.
- **N4 Drop-in for pgjdbc:** exception parity, driver name, vendor-extension ring,
  pgjdbc-suite burn-down.
- **N5 Faster than pgjdbc:** benchmark harness, pipelining, batch rewrite, zero-copy
  framing, differential harness.
- **N6 Smarter and easier (the moat):** OpenTelemetry/Micrometer observability,
  resilience, type-safe row mapping, pipelining ergonomics.
- **N7 1.0 release:** reproducible signed Maven Central artifacts + complete docs.
- **N8 Advanced/optional (post-1.0):** replication, advanced JDBC, LOB streaming.

## First useful JDBC release (the MVP cut line)

The ruthless minimum for a first artifact people can actually use:

- connect over TLS + SCRAM (and trust/cleartext/MD5)
- simple + extended query protocols
- the pull result stream
- common scalar + temporal codecs
- transactions (autocommit + explicit)
- cancellation and timeouts
- prepared statements with prepareThreshold + cache
- JDBC `Driver`, `Connection`, `Statement`, `PreparedStatement`, the SQL rewrite
  layer, forward-only `ResultSet`, basic `DatabaseMetaData`, generated keys
- a simple `DataSource`
- batching
- protocol 3.0 default (3.2 opt-in)

Status (2026-07-15): every bullet is implemented, and the driver is well past
the cut line (COPY, LISTEN/NOTIFY, large objects, multi-host, XA,
scrollable/updatable result sets, PgBouncer modes, refcursor support). The two
verification gaps this section used to carry -- no functional `DataSource`
test, and the hand-written `DatabaseMetaData` catalog queries never run
against a server -- were closed by N1.18 (2026-07-13).

---

## Current state and priority queue (2026-07-25)

Snapshot as of ~916 commits (status figures refreshed 2026-07-15 per
finding-2026-07-15 F7). The eleventh-round audit (2026-07-10) was followed the
same day by a remediation wave of ~28 commits that closed nearly all of its
findings; since then N1.18/N1.21/N1.22 landed along with benchmark runs
007-011 and several pgjdbc-baseline refreshes. Where this section and an older
phase annotation disagree, this section is newer.

**Where we are:**

- Phases 0-24: code-complete through the MVP cut line and well beyond. Open
  phase items: C17.3, C21.x, C22.2/C22.3, C23.15, and
  C24.1/C24.3/C24.5/C24.6/C24.8. (C0.9 and C24.7 -- CI -- are now closed; see
  below. C11.4 closed 2026-07-11: the general pipelining API landed as
  `PgPipeline`, ADR-0019, with the JDBC plain-statement batch as its first
  consumer.)
- The 2026-07-10 remediation wave closed, among others: the materialized-result
  fidelity regressions (default JDBC result sets now buffer **raw row bytes
  with lazy per-getter decode**, so getString/decode behavior matches the
  streaming path and one bad column no longer fails the whole query); the
  query-timeout cancel now runs on a virtual thread with a bounded unix-socket
  cancel connect; `getObject` returns `java.sql` temporal types per JDBC
  Appendix B; unknown JDBC escapes surface as `SQLException`; fetchSize>0 only
  streams outside autocommit (pgjdbc cursor-mode parity); auth secrets are
  scrubbed from the outbound buffer after flush; `setByte`/`setShort` bind as
  int2; 0A000 re-prepare is skipped in a failed transaction; `DEALLOCATE ALL`
  invalidates the cache; batch encode failures release the connection; the
  cancel-disarm race is guarded; the compat `PSQLException` factory installs
  per-connect instead of JVM-globally; Calendar-parameterized temporal
  getters/setters honor the Calendar; the listener thread's shared collections
  are safe; jdbc/compat -> protocol layering was restored **with a guard**; and
  refcursor columns/OUT parameters materialize as FETCHed ResultSets.
- **pgjdbc suite (N4.7), honest baseline** (`compat-suites/pgjdbc`, REL42.7.13
  vs PG16). The current measurement lives with N4.7 below and is the one to
  quote: **7331 testcases -> 6851 passed / 424 failed** as of 2026-07-28, 164
  runnable files with 84 excluded. (This summary previously carried a 2026-07-25
  snapshot -- 7096 -> 6599/443/54 over 146 files -- which the excluded-class
  burn-down superseded by widening the measured set; it is left out rather than
  restated, since two counts of the same thing in one document is how the drift
  started.) Flaky tests are held out of the gated set. Refcursor support alone converted 1544
  failures at the original 5770/1269 baseline; the burn-down since (batch
  failure semantics, date round-trips, arrays, PGobject/interval fixes) is
  locked in by per-fix baseline refreshes. The live cluster ranking is
  `compat-suites/pgjdbc/KNOWN-FAILURES.md`. Earlier "0 failures" numbers were
  vacuous (the test JVM was silently running real pgjdbc); a driver-identity
  guard now proves the swap on every run.
- **Hibernate ORM suite** (6.6.54, re-run 2026-07-25): 16030 testcases ->
  **13713 passed, 111 failed**, 1950 skipped, 256 known-incompatible. The gate
  reports FAIL, but that is a known defect in the gate itself, not a
  regression: it keys on JUnit display names that embed an unstable parameter
  index, so one class's seven failures reappear under permuted indices. See
  `docs/follow-up.md`.
- **Performance:** committed reports are in `docs/benchmarks/` (latest
  `pgjava-vs-pgjdbc-015.md`; runs 007+ postdate the materialization rework, so
  N1.22's re-baseline is done). Selects are at parity (~101-103% of pgjdbc);
  run 015 has the compat layer allocating exactly what the native driver does
  on every read workload (100% of pgjdbc on null-heavy, 74% on wide rows) now
  that the result-set proxy is gone; COPY still allocates ~3x less
  than pgjdbc. **The JMH micro-harness landed** (`postgresql-client-bench-jmh`)
  and its deterministic bytes/op reference is committed
  (`docs/benchmarks/micro-bytes-per-op-002.md`, extended by run 003), which is
  now the tracked KPI for write-side work.
- **CI:** live on GitHub Actions and **green** (N1.6 closed). The workflow
  (`.github/workflows/ci.yml`) runs five jobs: `unit + gates`, the GraalVM
  `native-image smoke`, the `integration` matrix (Testcontainers, including the
  PgBouncer transaction-pooling ITs), `integration-lts` (postgres:17 on JDK 25),
  and `integration-protocol-3-2` (postgres:18 with `protocolVersion=latest`).
  The matrix runs the ADR-0004 maintained floor (14-18) on pull requests and the
  full supported range (9.1-18) on pushes to main, so PR feedback stays cheap
  without narrowing what is actually covered. Every claim in this plan now has an
  automated safety net.
- N6 (observability/resilience), N7 (release), N8 (advanced): not started, by
  design. ADR-0017 (PgJson) and ADR-0018 (record mapping) are accepted designs
  awaiting implementation.
- **Package root and coordinates migrated (ADR-0022, 2026-07-25).** Everything
  ships under `org.postgresql.client` with groupId `org.postgresql` and
  `postgresql-client*` artifacts; the checkout root stays `pg-java`. Unit and
  integration counts were identical across the move (1192 and 652), and both
  compat suites were re-run against it.

**Priority queue (work top to bottom):**

1. **P0 -- N1.22: re-baseline.** DONE (benchmark runs 007-011 committed,
   baseline refreshed repeatedly, plan figures updated 2026-07-15).
2. **P1 -- correctness residuals.** DONE: N1.19 (fail-loudly charset decoding)
   and the N1.21 low-severity sweep both landed.
3. **P1 -- N1.18: verify what we ship.** DONE 2026-07-13 (DatabaseMetaData
   catalog ITs, DataSource functional test, targetServerType selection tests,
   XA/pooled DataSource tests, the TLS negative matrix incl. client-cert).
4. **P2 -- pgjdbc drop-in (N4).** N4.7 cluster burn-down (batch failure
   semantics next, then quoting, dates, metadata, PGobject); N4.3 remainder
   (addDataType, getObject->PGobject); N1.20 doc/metadata honesty.
5. **P2 -- JDBC breadth residuals (N3).** DONE 2026-07-28 (N3.9 CALL + INOUT,
   N3.10 generated-keys-by-index, N3.11 secondary metadata methods).
6. **P3 -- performance (N5).** JMH micro-harness (N5.1), write-side allocation
   (N5.7), batch statement reuse (N5.9), then quantification (N5.5) and the
   differential harness (N5.6).
7. **P3 -- pre-1.0 API lockdown (N7.3).**
8. **P4 -- N6 observability/resilience/ergonomics, then N7 release
   engineering, then N8.**

---

## Phase 0 -- Foundations and decisions

- [x] **C0.1** Scaffold parent + `postgresql-client-protocol` + `postgresql-client` modules. (no tests)
- [x] **C0.2** Add this plan. (no tests)
- [x] **C0.3** ADR-0001..0004. (no tests)
- [x] **C0.4** ADR-0005..0008. (no tests)
- [x] **C0.5** ADR-0009..0013. (no tests)
- [x] **C0.6** Build hardening: enforcer (Java 21, dep convergence), Surefire +
  Failsafe, integration-test profile. (no tests)
- [x] **C0.7** Dependency license gate (`docs/dependencies.md`). (no tests)
- [x] **C0.8** Code style: Spotless (palantir-java-format) + `.editorconfig`;
  the ASCII-only policy is gated by `AsciiSourcePolicyTest` (N1.8). (no tests)
- [x] **C0.9** CI workflow: build + unit on push/PR; integration matrix (PG
  18/17/16/15/14 + a PgBouncer job). Live on GitHub Actions and green (= N1.6).
  (no tests)
- [x] **C0.10** Test-support: Testcontainers base class + smoke test. (it)

## Phase 1 -- Protocol primitives (postgresql-client-protocol)

- [x] **C1.1** Buffer utilities: growable big-endian write buffer, read cursor,
  helpers, byte slices. (unit)
- [x] **C1.2** Protocol constants: version codes, message types, auth subtypes,
  format codes, well-known OID catalog. (unit)
- [x] **C1.3** Frame reader (incremental, sans-I/O), length checked against the
  message cap **before** reading the body (default 1 GiB). (unit)
- [x] **C1.4** Frame writer. (unit)

## Phase 2 -- Message model and codecs (postgresql-client-protocol)

- [x] **C2.1** `ErrorResponse`/`NoticeResponse`, full field parsing. (unit)
- [x] **C2.2** Backend auth family decode (incl. GSS/SSPI decoded-only). (unit)
- [x] **C2.3** `ParameterStatus`, `BackendKeyData` (variable-length secret),
  `ReadyForQuery`. (unit)
- [x] **C2.4** `RowDescription`, `NoData`, `ParameterDescription`. (unit)
- [x] **C2.5** `DataRow`, `CommandComplete`, `EmptyQueryResponse`,
  `PortalSuspended`. (unit)
- [x] **C2.6** `ParseComplete`, `BindComplete`, `CloseComplete`,
  `NotificationResponse`, `NegotiateProtocolVersion`. (unit)
- [x] **C2.7** Backend COPY messages and `FunctionCallResponse`. (unit)
- [x] **C2.8** Frontend startup-phase encoders; `CancelRequest` is
  protocol-version aware. (unit)
- [x] **C2.9** Frontend auth messages. (unit)
- [x] **C2.10** Frontend simple query. (unit)
- [x] **C2.11** Frontend extended-protocol messages. (unit)
- [x] **C2.12** Frontend COPY, `FunctionCall`, `Terminate`. (unit)
- [x] **C2.13** Golden round-trip tests. Fixtures are **spec-derived**, not yet
  captured from libpq/Wireshark (capture corpus tracked under N7.3). (unit)
- [x] **C2.14** Structured wire-compatibility corpus (manifest-driven).
  Missing categories -- extended-query, COPY, SASL, proxy captures -- tracked
  under N7.3. (unit)

## Phase 3 -- Sans-I/O codec facade (postgresql-client-protocol)

- [x] **C3.1** `ProtocolDecoder` (phase-aware). (unit)
- [x] **C3.2** `ProtocolEncoder`. (unit)
- [x] **C3.3** Property/fuzz tests: malformed input never crashes or
  over-allocates. (unit)
- [x] **C3.4** `module-info.java`; verified dependency-free. (unit)

## Phase 4 -- Core foundations, no I/O (postgresql-client)

- [x] **C4.1** Public native API skeleton (ADR-0006). (unit)
- [x] **C4.2** Exception and warning model (ADR-0007). (unit)
- [x] **C4.3** Event/listener SPI. (unit)
- [x] **C4.4** Capability/compatibility model (ADR-0004). (unit)
- [x] **C4.5** Buffer/memory management (ADR-0008). (unit)
- [x] **C4.6** Secret-handling utilities (ADR-0010). (unit)

## Phase 5 -- Transport and configuration (postgresql-client)

- [x] **C5.1** Configuration model (immutable + builder; secrets redacted). (unit)
- [x] **C5.2** Connection string parsing: URIs and key-value, multi-host, IPv6,
  `hostaddr`, `PG*` env vars, percent-decoding, precedence. (unit)
- [x] **C5.3** `.pgpass`/passfile and `pg_service.conf`. (unit)
- [x] **C5.4** `Transport` interface + in-memory `ScriptedTransport`. (unit)
- [x] **C5.5** Programmable mock PostgreSQL server (test-only). (unit)
- [x] **C5.6** Blocking socket transport (`ReentrantLock`-guarded I/O; a
  user-supplied `SocketFactory` is honored). (it)
- [x] **C5.7** Unix-domain socket transport. Read timeouts are honored via a
  non-destructive `parkNanos` deadline poll (no `SO_TIMEOUT` on AF_UNIX; a
  `Selector` would pin). An IT against a real server over a unix socket is
  tracked in N1.18. (unit)

## Phase 6 -- Startup, trust auth, and the walking skeleton (postgresql-client)

- [x] **C6.1** Startup orchestration (default 3.0; `latest`/`3.2` handle
  `NegotiateProtocolVersion`). (unit)
- [x] **C6.2** Trust / `AuthenticationOk` end-to-end. Covered by the mock-server
  test; a trust-auth IT against a real server is tracked in N1.18. (unit)
- [x] **C6.3** Minimal pull-cursor simple-query executor. **Milestone M1.**
  (unit + it)

## Phase 7 -- TLS / transport security (postgresql-client)

- [x] **C7.1** `SSLRequest` negotiation + socket upgrade; prefer/allow
  reconnect dance. (it)
- [x] **C7.2** `sslmode` spectrum + `ssl=true` = verify cert+hostname. Negative
  coverage exists for untrusted-CA and hostname-mismatch; the expired-cert case
  is tracked in N1.18. (it)
- [x] **C7.3** Trust material: system store vs CA file, mutual TLS, CRL, SNI,
  TLS min/max, custom `SSLContext`/`SSLSocketFactory`. Code complete; the
  mTLS/CRL/SNI/min-max/custom-context test matrix is tracked in N1.18. (unit + it)
- [x] **C7.4** Direct TLS (`sslnegotiation=direct`, PG17+), gated to require+. (it)
- [x] **C7.5** Capture `tls-server-end-point` channel-binding data. (unit + it)

## Phase 8 -- Authentication completion (postgresql-client)

- [x] **C8.1** Cleartext password auth (`char[]`, zeroed). (unit + it)
- [x] **C8.2** MD5 password auth; `require_auth` refusal honored. (unit + it)
- [x] **C8.3** SASL `SCRAM-SHA-256` via ongres. (it)
- [x] **C8.4** `SCRAM-SHA-256-PLUS` channel binding + downgrade protection. (it)
- [x] **C8.5** `require_auth` policy + clear unsupported-mechanism errors. (unit + it)
- [x] **C8.6** Post-auth bootstrap: capabilities, forced UTF8/ISO defaults. (unit + it)

## Phase 9 -- Pull-stream result API and simple-query completion (postgresql-client)

- [x] **C9.1** `PgResultStream`/`Row` semantics finalized. (unit + it)
- [x] **C9.2** Async-message handling central to the executor; runtime
  `ParameterStatus` changes applied to live state. (unit + it)
- [x] **C9.3** Error handling and aborted-transaction state; broken vs
  reusable. (unit + it)
- [x] **C9.4** Adapters on the cursor. (unit + it)
- [x] **C9.5** API-review checkpoint. (no tests)

## Phase 10 -- Type system and value codecs (postgresql-client)

- [x] **C10.1** Codec SPI + registry; format negotiation. (unit)
- [x] **C10.2** Text/raw fallback codec + typed getters. (unit + it)
- [x] **C10.3** Unknown-parameter/null typing and `setString` policy. (unit + it)
- [x] **C10.4** Core primitive codecs (bool, ints, floats, numeric, text,
  bytea; typmod). (unit + it)
- [x] **C10.5** Temporal codecs incl. +/-infinity, BC/large years. (unit + it)
- [x] **C10.6** uuid, json/jsonb (as text), inet/cidr/macaddr/macaddr8. (unit + it)
- [x] **C10.7** Remaining scalars: xml, money, bit/varbit. (unit + it)
- [x] **C10.8** Arrays, including enum/composite/domain element arrays. (unit + it)
- [x] **C10.9** Per-database type cache with same-connection DDL/DISCARD
  invalidation (cross-connection same-OID alters need
  reset/`invalidateTypes()`, documented). (unit + it)
- [x] **C10.10** Range and multirange (gated PG14+). (unit + it)
- [x] **C10.11** User-codec extension point. (unit + it)

## Phase 11 -- Extended query protocol (postgresql-client)

- [x] **C11.1** Parameterized query via unnamed statement/portal fast path;
  query-mode knob. (unit + it)
- [x] **C11.2** Portals + fetch size (bounded `Execute` + `PortalSuspended`
  resumption). (unit + it)
- [x] **C11.3** Result format policy (binary vs text per column). (unit + it)
- [x] **C11.4** Pipelining / batched extended messages with error-boundary
  semantics. (epic) (unit + it)
  Status: complete. The windowed pipelined **batch** path landed under N5.2;
  the general user-facing pipelining API landed under N6.4 as `PgPipeline`
  (ADR-0019), with both paths as facades over the shared `PipelinedExchange`
  engine and explicit Sync placement as the public error boundary.
- [x] **C11.5** API-review checkpoint. (no tests)

## Phase 12 -- Prepared statements and cache (postgresql-client)

- [x] **C12.1** Prepared statement objects (named); Describe metadata; reuse.
  (unit + it)
- [x] **C12.2** prepareThreshold + cache + transparent re-prepare. (epic)
  (unit + it)
  Durable notes: the key is SQL + search_path + declared parameter-type OIDs
  (the OIDs are also declared in the promoted `Parse`); the budget is an
  entry-count LRU (deliberate); `search_path` is client-tracked (the server
  does not report it via `ParameterStatus`) and session commands conservatively
  invalidate; the server's own plan revalidation (PG 9.3+) backstops changes
  the client cannot see; busy-time deallocations queue and flush at idle;
  0A000 re-prepare is skipped inside a failed transaction; `DEALLOCATE ALL`
  invalidates the cache. Still open: SQLSTATE 26000 is not retried
  (`docs/follow-up.md`, C12.2 section) -- part of N1.21.

## Phase 13 -- Transactions and session state (postgresql-client)

- [x] **C13.1** Transaction control (autocommit, implicit transactions,
  status from `ReadyForQuery`). (unit + it)
- [x] **C13.2** Failed-transaction state; savepoint-based autosave/retry mode.
  (unit + it)
- [x] **C13.3** Savepoints; isolation/read-only timing (applied at `BEGIN`, by
  design); search_path/application_name. (unit + it)

## Phase 14 -- Cancellation and timeouts (postgresql-client)

- [x] **C14.1** Out-of-band cancellation, keyed to the negotiated protocol;
  opaque middleware keys preserved. The cancel side connection negotiates TLS
  when the cancelled connection is encrypted; unix-socket cancels stay
  plaintext and the cancel connect is bounded. (it)
- [x] **C14.2** Client query/statement timeout; socket read timeouts on all
  three transports; post-cancel recovery. The timeout cancel runs on a virtual
  thread (the shared timer never blocks); disarm CAS-stops a cancel task that
  has not yet started, and the busy pre-check narrows the remaining window to
  the protocol-inherent race -- a cancel already in flight when the query
  completes can still land on the next query (the code documents this; the
  window cannot be closed entirely). `cancel()` with no query in flight is a
  no-op. (unit + it)

## Phase 15 -- Resource lifecycle (postgresql-client)

- [x] **C15.1** Close semantics; broken vs reusable. (unit + it)
- [x] **C15.2** Cleanup after failed auth/startup and protocol violations. (unit + it)
- [x] **C15.3** Reset/validate for external pools (`DISCARD ALL`, liveness,
  graceful `Terminate`). No built-in pool. (unit + it)

## Phase 16 -- Pooler and proxy compatibility (postgresql-client)

- [x] **C16.1** Pooler-compatible mode + PgBouncer transaction-pooling ITs.
  (epic) (it)

## Phase 17 -- COPY (postgresql-client)

- [x] **C17.1** COPY OUT stream. (unit + it)
- [x] **C17.2** COPY IN stream (coalesced writes, 64 KiB flush threshold).
  (unit + it)
- [ ] **C17.3** COPY format helpers (text/CSV/binary). Deferrable. (unit + it)

## Phase 18 -- LISTEN / NOTIFY (postgresql-client)

- [x] **C18.1** Polling delivery baseline + dedicated background listener
  (virtual-thread reader; queries rejected while listening; desync marks
  broken; resumable stop). (epic) (unit + it)

## Phase 19 -- Large objects (postgresql-client)

- [x] **C19.1** `lo_*` fastpath API incl. 64-bit seek/tell/size. (unit + it)

## Phase 20 -- Multi-host and failover (postgresql-client)

- [x] **C20.1** Multi-host connect, `targetServerType`, load balancing,
  failover on connect; cancellation targets the actually-connected host.
  Selection/load-balancing tests are tracked in N1.18. (it)

## Phase 21 -- Replication (postgresql-client, advanced/optional)

- [ ] **C21.1** Physical replication (`START_REPLICATION`, CopyBoth,
  keepalives). (it)
- [ ] **C21.2** Logical replication / decoding stream. (it)

## Phase 22 -- Observability, resilience, core modularization (postgresql-client)

- [x] **C22.1** SLF4J-API logging; secrets never logged; URLs redacted. Log-site
  coverage is still thin (a few connect/broken debug lines); broaden with N6.1.
  (unit)
- [ ] **C22.2** Tracing/metrics adapters over the event SPI (side modules,
  = N6.1). (unit)
- [ ] **C22.3** Failure-injection/resilience tests (= N6.2). (unit + it)
- [x] **C22.4** `module-info.java` for `postgresql-client`. (unit)

## Phase 23 -- JDBC layer (postgresql-client-jdbc)

- [x] **C23.1** Module scaffold. (no tests)
- [x] **C23.2** SQL rewrite/parse layer (real lexer; `?` -> `$n`; JDBC escape
  syntax; refuses `standard_conforming_strings=off` at connect). (epic) (unit)
- [x] **C23.3** `java.sql.Driver` + registration/arbitration (ADR-0015). (unit + it)
- [x] **C23.4** `Connection` basics; `isValid(int)` honors its timeout. (unit + it)
- [x] **C23.5** Simple `DataSource`. Functional (connection-obtaining) test is
  tracked in N1.18. (unit + it)
- [x] **C23.6** `Statement`: execute/Query/Update/LargeUpdate, update counts,
  fetch size, max rows, escape processing, and multiple result sets (N3.8).
  (unit + it)
- [x] **C23.7** Forward-only `ResultSet` + `ResultSetMetaData`. **Result-set
  model:** the default (fetchSize=0) result set materializes raw row bytes at
  execute time with lazy per-getter decode (pgjdbc parity; results survive the
  statement and interleave freely); `fetchSize > 0` outside autocommit streams
  through a portal; transaction boundaries close open streaming cursors;
  refcursor columns read back as FETCHed ResultSets. (unit + it)
- [x] **C23.8** `PreparedStatement` + `ParameterMetaData`. **M5.** (unit + it)
- [x] **C23.9** JDBC <-> core type mapping. `getObject` returns `java.sql`
  temporal types per JDBC Appendix B (java.time via `getObject(col, Class)`);
  Calendar variants honor the Calendar. (unit + it)
- [x] **C23.10** `SQLException` mapping (DETAIL/HINT folded into the message,
  structured fields via the cause). (unit + it)
- [x] **C23.11** Generated keys (lexer-based `RETURNING` splice), holdability,
  savepoints. (unit + it)
- [x] **C23.12** `DatabaseMetaData` basics. The seven hand-written catalog
  queries have never run against a real server -- ITs tracked in N1.18. (unit + it)
- [x] **C23.13** Batch execution: pipelined windows (N5.2), array rewrite
  (ADR-0014), multi-VALUES rewrite (ADR-0016), failure clearing in `finally`.
  (unit + it)
- [x] **C23.14** `module-info.java`. (unit)
- [ ] **C23.15** JDBC compliance / conformance suite with the triage matrix.
  The matrix (`docs/jdbc-conformance-matrix.md`) and its drift-pinning test
  landed (N3.5); the server-executing conformance assertions remain (ride the
  JDBC IT suite). (it)
- [ ] **C23.16** Advanced JDBC. **Largely implemented:** `PgCallableStatement`
  (function form + refcursor OUT), XA (real 2PC, xid-tracked),
  pooled-connection DataSources, scroll-insensitive/updatable result sets,
  read-side `Array`/`Blob`/`Clob`/`SQLXML`/`Struct`, write-side
  `setArray`/`createArrayOf`, CALL procedures + INOUT (N3.9), and the secondary
  metadata methods (N3.11). **Remaining, broken out:** deeper
  scrollable/updatable result sets (N8.2) and the conformance suite (C23.15).
  (epic) (unit + it)

## Phase 24 -- Quality, packaging, release

- [ ] **C24.1** JMH benchmarks with explicit pgjdbc comparisons (= N5.1). (no tests)
- [x] **C24.2** Virtual-thread pinning test under load (`VirtualThreadPinningIT`,
  JFR-based). (it)
- [ ] **C24.3** Differential test harness vs libpq/pgjdbc (= N5.6). (it)
- [x] **C24.4** Coverage gates (JaCoCo per-module check, 0.20 floor -- a
  regression tripwire, not an assurance gate) plus `-Xlint:all` under `-Werror`
  and NullAway at ERROR over the protocol and core packages; the jdbc/compat
  modules remain, see `docs/follow-up.md` N1.9. (no tests)
- [ ] **C24.5** Expanded fuzzing. (unit)
- [ ] **C24.6** Javadoc, user guide, docs site (= N7.2). (no tests)
- [x] **C24.7** PostgreSQL version matrix + PgBouncer job in CI (= N1.6). (it)
- [ ] **C24.8** Release engineering (= N7.1; the reproducible-build timestamp
  is already set). (no tests)

---

## Post-MVP milestones (N1-N8): path to best-in-class

This section sequences the work that makes pg-java the **best** PostgreSQL
driver on the JVM. It was originally distilled from eleven external audit
rounds (the `docs/analysis*.md` series, since deleted -- see git history) plus
the committed benchmark reports; every still-open finding from those rounds is
now a numbered item below, and the durable non-task knowledge they produced is
in "Notes from the audit rounds" near the end of this document.

**What "best" means (measurable, not a vibe):**

- **Faster:** reproducible JMH benchmarks vs pgjdbc on every key path; parity-or-better
  everywhere, a decisive win under high virtual-thread concurrency.
- **Smarter:** built-in observability, first-class pipelining, binary-everywhere, and
  resilience that pgjdbc users otherwise bolt on themselves.
- **Easier:** a misuse-resistant PostgreSQL-native API and a JDBC layer clean enough
  that Hibernate/Flyway/Spring run unmodified.
- **Cleaner:** strict layering with zero deviations, zero-dep protocol core, enforced
  ASCII/format/static-analysis gates, reproducible signed releases, ADRs ahead of code.

**Ordering principle (non-negotiable):** trust before breadth before speed before
flash. N1 and N2 come first.

### N1 -- Correct and trustworthy

Convert every claim into something fixed or verified by automation.

- [x] **N1.1** Pull-stream auto-close on full drain; code and docs agree.
- [x] **N1.2** JDBC `setQueryTimeout`/`setNetworkTimeout`/`maxFieldSize`
  enforced end to end (armed before send, every exit path disarms).
- [x] **N1.3** Write/flush failures mark the connection broken.
- [x] **N1.4** `QueryMode.SIMPLE` honored for params; `getString` uses session
  encoding; cache bookkeeping pruned on eviction.
- [x] **N1.5** Low cluster: `PgConnection` interface, `execute(List<?>)`,
  bounded `isValid(Duration)`.
- [x] **N1.6** Stand up CI (C0.9 + C24.7): unit on push/PR; integration matrix
  across postgres 14..18 + the PgBouncer job. Live on GitHub Actions and green
  (manually confirmed): the `unit + gates`, GraalVM `native-image smoke`, and
  per-version `integration` jobs all pass, with version-gated suites skipping on
  older servers. Longer term the matrix extends below 14 (toward 9.1) using the
  capability gating that already exists.
- [x] **N1.7** Virtual-thread non-pinning load test (C24.2).
- [x] **N1.8** ASCII-only policy gated by `AsciiSourcePolicyTest`.
- [x] **N1.9** JaCoCo coverage gate, `-Xlint:all` under `-Werror`, and NullAway
  at ERROR over `org.postgresql.client.protocol` and `org.postgresql.client.core`
  (jdbc/compat and the remaining tools deferred: `docs/follow-up.md` N1.9).
- [x] **N1.10** README/status reconciliation.
- [x] **N1.11** Multi-statement trailing error no longer swallowed
  (`drainToReadyForQuery` captures and rethrows).
- [x] **N1.12** Fourth-round findings absorbed (array-batch clearing,
  RETURNING-after-comment splice, boolean coercion, length-honoring stream
  setters, network-timeout preservation, per-value-cap doc downgrade).
- [x] **N1.13** Fifth-round findings absorbed (parameter-OID declaration at
  promotion + typed cache key, user-type array decode, type-cache DDL
  invalidation, TLS cancel, buffer shrink-on-idle, login-deadline disarm on
  `Error`, BC/wide-year date text fallback, doc-drift cluster).
- [x] **N1.14** Deferred-deallocation queue: busy-time `Close` requests queue
  and flush at the next idle boundary.
- [x] **N1.15** Sixth-round findings absorbed (unix-socket read timeout,
  unterminated-quote connection-string rejection, `BackendKeyData` minimum
  secret length). Residuals routed: statement-event-listener no-ops -> N1.20;
  optional owner guard -> N6.2.
- [x] **N1.16** Seventh-round findings absorbed (pipelined batch rejects
  row-returning elements; per-type-profile parse runs; incremental batch
  encode; `setShort`/`setByte` bind int2). Residual routed: compat "drop-in"
  wording -> N1.20.
- [x] **N1.17** Tenth/eleventh-round High+Medium cluster closed by the
  2026-07-10 remediation wave (see "Current state" above for the list).
  Residuals broken out: fail-loudly charset decoding -> N1.19;
  large-object-backed Blob/Clob -> N4.7; the remaining Low items -> N1.21.
- [x] **N1.18** Close the shipped-but-untested surfaces (landed 2026-07-13;
  test work only).
  - [x] `DatabaseMetaData` catalog ITs (`DatabaseMetaDataCatalogIT`): the seven
    hand-written pg_catalog queries ran against a real server for the first
    time; the false `PgDatabaseMetaDataTest` javadoc is fixed. Discovered:
    `getColumns` selected `pg_attribute.attgenerated` unconditionally, erroring
    on pre-12 servers -- fixed the next day (version-branched selections;
    `DatabaseMetaDataCatalogIT` runs ungated on every matrix leg, see
    `docs/follow-up.md`).
  - [x] `PgSimpleDataSource` functional tests (`PgSimpleDataSourceTest` +
    `DataSourceRingIT`): bean mapping, URL precedence, real connections.
  - [x] `targetServerType`/`loadBalanceHosts` selection
    (`TargetServerTypeSelectionTest`): loopback fakes cover type filtering,
    the preferred-type two-pass fallback, dead-host failover, and the shuffle.
  - [x] XA/pooling DataSource ring (`DataSourceRingIT`): pooled logical
    handles + connection events, one-phase XA commit/rollback durability.
  - [x] TLS negative matrix (`TlsNegativeMatrixIT` + unit
    `SslMaterialsClientKeyTest`): expired certificate, mutual TLS incl.
    encrypted client key (closing the N2.5 deferred gap), CRL, SNI, TLS
    min/max pinning, custom `SSLContext`/`SSLSocketFactory` hooks.
  - [x] Unix-socket (`UnixSocketIT`, assumption-gated to Linux hosts) and
    trust-auth (`TrustAuthIT`, incl. the require_auth interplay) ITs.
- [x] **N1.19** Fail-loudly charset decoding (ADR-0011): invalid server bytes
  used to decode to U+FFFD via `new String(bytes, charset)` and unknown
  encoding names fell back to UTF-8 (`PgEncodings`), so SQL_ASCII databases
  could silently corrupt. Landed 2026-07-13: `CodecContext.decode` (reporting
  `CharsetDecoder` wrapped in `PgException`, ASCII fast path) backs every
  server-byte text decode; `PgEncodings` throws `PgConfigurationException` for
  unmappable names; `SessionBootstrap` warns on a `SQL_ASCII` server encoding.
  (unit)
- [x] **N1.20** Doc/metadata honesty cluster (closed 2026-07-16):
  - [x] Amend ADR-0005 (and any remaining plan text) for the JDBC
    materialize-by-default result model (ADR-0005 Amendments section).
  - [x] Compat scope wording: pom + module-info aligned on "migration aid, not
    a certified drop-in"; `CompatScopeWordingTest` keeps the three sources
    (pom, module-info, README) from drifting apart.
  - [x] `PgPooledConnection.add/removeStatementEventListener` recorded in the
    conformance matrix as the one documented no-op exception to the
    unsupported-methods-throw rule, pinned by `JdbcConformanceMatrixTest`.
  - [x] `PgResultSet` class javadoc refreshed (materialize-by-default,
    scrollable/updatable modes).
- [x] **N1.21** Low-severity correctness sweep (residuals from the audit
  rounds; landed 2026-07-13, one commit per item plus test commits):
  - [x] BC/year-0 `LocalDate` text-encode emitted forms PostgreSQL rejects
    ("0000-01-01", "-0043-03-15" instead of "0044-03-15 BC"); now era-aware
    for date, timestamp, and timestamptz encode.
  - [x] `getString` differed between text and binary wire formats (bool "t"
    vs "true", timestamp space vs 'T', date infinity spelling) once a
    statement was promoted; bool/date/time/timestamp `textValue` now render
    the binary value in PostgreSQL's text-output shape.
  - [x] Interval ISO parse overflow: components now fail loudly outside the
    int range (the double-based seconds parse silently clamped).
  - [x] `SimpleRow` binary fast paths validate the wire width; binary array
    decode caps ndim at MAXDIM, bounds the dims product against the value
    size, and rejects element lengths escaping the value slice.
  - [x] SQLSTATE 26000 now retries once like the 0A000 path (skipped in a
    FAILED transaction; `docs/follow-up.md`, C12.2 section).
  - [x] `refreshRow` throws `SQLFeatureNotSupportedException`; `setClientInfo`
    raises `SQLClientInfoException` for unsupported properties; statement
    warnings are scoped per statement with a statement-local clear.
  - [x] Query timeout second stage: if the out-of-band cancel does not end
    the query within a 5s grace, the socket is closed and the connection
    reports broken.
- [x] **N1.22** Re-baseline after the 2026-07-10 remediation wave: benchmark
  runs 007-011 committed (`docs/benchmarks/pgjava-vs-pgjdbc-007..011.md`), the
  pgjdbc-suite baseline refreshed repeatedly (gated baseline 6198/841/54 as of
  2026-07-15), and the figures quoted in this plan updated (2026-07-15,
  finding-2026-07-15 F7).

Exit: green CI on the full PG matrix + PgBouncer (done, N1.6); non-pinning test
passing; zero known High/Medium correctness findings; the shipped-but-untested
surfaces closed (N1.18); coverage and ASCII gates enforced.

### N2 -- Secure by default, for real

- [x] **N2.1** ADR-0009 language reconciled with the shipped `prefer` default;
  a stronger default remains a deliberate, unmade product choice.
- [x] **N2.2** Message cap defaults to 1 GiB (was unlimited); `UNLIMITED` is an
  explicit opt-in.
- [x] **N2.3** Connect-time WARN when a session ends up unauthenticated.
- [x] **N2.4** Secret zeroing finished (`Secret.toUtf8Bytes` intermediates,
  PKCS#8 passphrase copies); `byte[]`-record identity semantics documented.
- [x] **N2.5** Negative-TLS + `require_auth` refusal matrix end-to-end
  (mutual-TLS end-to-end deferred: `docs/follow-up.md` N2.5 section, also
  N1.18).
- [x] **N2.6** Encoder/decoder hardening: 16-bit count validation; strict
  trailing-byte policy for fixed-shape messages, lenient for variable-shape.
- [x] **N2.7** Malicious-server matrix (framing/size-limit/downgrade unit
  suites; the cancellation-race case is deferred: `docs/follow-up.md` N2.7
  section).
- [x] **N2.8** Credential-provider secret-zeroing regression fixed
  (`Authenticator.cleanup()` in a `finally` around the handshake).
- [x] **N2.9** Reflective `authenticationPluginClassName` loader hardened
  (never from the URL; type-check before class init). The hard TLS gate for
  cleartext/MD5 credentials landed with the ADR-0009 amendment
  (`StandardAuthenticator.guardPlaintextDisclosure`, opt-out
  `allowUnencryptedPasswordAuth`; `docs/follow-up.md`, N2.9 section).
- [x] **N2.10** `FrameReader` length-overflow fix (long arithmetic).
- [x] **N2.11** Opt-in per-value cap wired into the DataRow path (fail-fast
  policy check; connection stays usable).
- [x] **N2.12** WARN at the moment a password/MD5 digest is about to cross a
  plaintext channel.
- [ ] **N2.13** Opt-in strict `secure` connection profile: a single named
  preset (verify-full + `channelBinding=require` +
  `require_auth=scram-sha-256-plus,scram-sha-256` + bounded limits) so
  security-sensitive deployments opt in with one knob; revisit the default
  posture (and the N2.9 TLS gate) when it lands.

Exit: defaults match the documented promise; the security/TLS matrix and the
malicious-server matrix run in CI (rides N1.6).

### N3 -- Feature-complete for mainstream apps

- [x] **N3.1** Array / range / interval parameter binding (element-type-keyed
  OID resolution; JDBC `createArrayOf`/`setArray` on top).
- [x] **N3.2** Binary result format on the prepared path (stable scalars,
  uuid/date/time/timestamp, numeric, arrays of binary-capable elements;
  timetz/interval/timestamptz deliberately text).
- [x] **N3.3** Primary `DatabaseMetaData` catalog queries (the secondary
  methods followed in N3.11).
- [x] **N3.4** JDBC type propagation: typed nulls (`TypedNull`), non-null
  `setObject(..., targetSqlType)` coercion, `RETURNING` for data-modifying
  `WITH`. Remainder broken out as N3.8/N3.9/N3.10.
- [x] **N3.5** Conformance triage matrix (`docs/jdbc-conformance-matrix.md`) +
  drift-pinning test.
- [x] **N3.6** JDBC IT harness (`AbstractJdbcPostgresIT`) + initial suite;
  expansion list in `docs/follow-up.md` (N3.6 section).
- [x] **N3.7** JDBC contract correctness cluster (maxRows drain, range-checked
  narrowing getters, lexer-based generated-keys rewrite, `{fn}` escape fixes,
  bounded stream setters).
- [x] **N3.8** Multiple result sets: a core `nextResult()` that ends a result by
  reading what follows it (a `ReadyForQuery` releases as before; a further
  result head defers release), plus `PgStatement.getMoreResults` wiring that
  buffers the whole execution up front so the connection is idle when
  `execute("select 1; select 2")` returns.
- [x] **N3.9** CALL procedures + INOUT: an `escapeSyntaxCallMode` connection
  property (`select`, `callIfNoReturn`, `call`), carried by core config and
  mapped through the compat layer; under CALL every parameter is an argument
  with an OUT-only one sent as NULL, and the OUT/INOUT values come back as the
  same single result row, so the accessors are unchanged.
- [x] **N3.10** Generated keys by column index: the buffered `RETURNING *`
  result is projected down to the requested ordinals, for `Statement` and
  `prepareStatement` alike, with an out-of-range ordinal rejected.
  `RETURNING *` yields the table's columns in declaration order, so ordinal n
  is position n - 1 with no catalog round trip; that holds for an INSERT into
  one table and not for SQL carrying its own RETURNING list. pgjdbc declines
  the feature outright (`0A000`).
- [x] **N3.11** Secondary `DatabaseMetaData` methods. Most of the original list
  (getProcedureColumns, getFunctionColumns, the *Privileges via `aclexplode`,
  getBestRowIdentifier, getClientInfoProperties) had already landed under N3.3;
  N3.11 added getVersionColumns (the `ctid` row) and getAttributes (a composite
  type's attributes). getSuperTypes/getSuperTables/getPseudoColumns stay
  shaped-empty and are now recorded as N/A rather than deferred: they describe
  SQL:1999 constructs PostgreSQL does not have. pgjdbc throws
  `SQLFeatureNotSupported` for all three.

Exit: the conformance matrix is published; an ORM-backed app boots and runs its
migration + CRUD suite unmodified, direct and through PgBouncer.

### N4 -- Drop-in for pgjdbc

- [x] **N4.1** Pluggable `SqlExceptionFactory` seam; the compat driver installs
  `PSQLException::from` per-connect (not JVM-global), so server errors surface
  as `PSQLException` + `ServerErrorMessage` without flattening native-driver
  exception subtypes elsewhere in the JVM.
- [x] **N4.2** `getDriverName()` returns the pgjdbc-identical
  `"PostgreSQL JDBC Driver"` (dialect autodetection).
- [ ] **N4.3** The vendor-extension ring. Landed: `PGobject`, geometric types,
  `PGInterval`, `CopyManager`, `LargeObjectManager`, `PGSimpleDataSource`, the
  `PGConnection` proxy (backend PID, notifications, COPY/LO APIs,
  `createArrayOf`, parameter statuses, escape helpers, `cancelQuery`,
  prepare-threshold and default-fetch-size accessors incl. pgjdbc's negative
  prepareThreshold semantics). Remaining: `addDataType` + the automatic
  `getObject` -> `PGobject` read path for unknown/custom types, and the
  COPY/LO/PID functional round-trips against a live server
  (`docs/follow-up.md`, N4.3 section).
- [x] **N4.4** Strict layering restored (core-owned `Oids` re-export,
  `inTransaction()`), and -- after a regression -- re-restored with a
  build-time guard so jdbc/compat cannot silently import protocol types again.
- [x] **N4.5** Runtime credential provider (`AuthenticationProvider` seam +
  pgjdbc `AuthenticationPlugin` adapter).
- [x] **N4.6** Compat scope described conservatively (migration aid, not yet a
  certified drop-in) in the README; the pom/module-info wording rides N1.20.
- [ ] **N4.7** pgjdbc-suite burn-down (`compat-suites/pgjdbc`, the real parity
  metric). Honest baseline (REL42.7.13 vs PG16): originally 7093 testcases ->
  5770 passed / 1269 failed / 54 skipped. As re-measured **2026-07-26**, after
  the excluded-class burn-down and the fixes it exposed:
  **7331 testcases -> 6841 passed / 434 failed / 56 skipped**, across 164
  runnable files with 84 excluded (never compile against the compat surface).
  The intermediate 574 was the burn-down alone: 18 files and 235 testcases moved
  from invisible to measured, every new failure inside them and nothing
  previously measured regressed. Fixing what that exposed took 574 to 511, the
  schema and large-object work took it to 467, and the statement/result-set work
  to 434, multiple result sets (N3.8) to 433 on 2026-07-27, and CALL procedures
  (N3.9) to **424 on 2026-07-28** (6851/7331 = 93.5% passing; the two
  `EscapeSyntaxCallMode*` classes and all of `ProcedureTransactionTest`).
  The ranking below was recomputed from the 2026-07-26 run (434 failures over
  78 classes) and supersedes the original cluster list,
  whose big items (batch semantics 194, quoting 144, dates 96, metadata 82,
  PGobject 78) have since been burned down.

  **Newly visible (2026-07-26) -- the two largest are done.** These arrived with
  the excluded-class burn-down. `ResultSetMetaDataTest` went from 13 failing
  methods to 1 and `jdbc2/ArrayTest` from 12 to 5, taking the suite from 574 to
  511 failing testcases with no regressions. Eleven defects came out of it, all
  fixed: `getURL` dropped host and port; `setObject` on a SQL NULL array threw
  NPE; `isAutoIncrement` and `isNullable` were hardcoded; composites reported
  `Types.OTHER`; precision/scale/display-size reported 0 for most types;
  `getColumnClassName` disagreed with `getObject` for int2, the temporal types,
  uuid, money and interval; `Array.getResultSet` was unimplemented;
  `createArrayOf` rejected the ANSI type-name spellings and inferred `text[]`
  from literal elements; temporal arrays materialized as `java.time` values;
  enum and domain codecs carried no type name. What remains in those two:
  - [ ] `ResultSetMetaDataTest.testCache` (1 of 4 parameterizations): pgjdbc
    caches base column names for the connection's life and expects a rename to
    stay invisible; we resolve per metadata instance. Documented divergence.
  - [ ] `jdbc2/ArrayTest` (5): two are pgjdbc's array parser diverging from the
    server on whitespace (see `docs/follow-up.md` -- do not "fix" by matching
    them); two need `getArray` to work for an array whose element type has no
    codec, including a non-comma delimiter (follow-up recorded); one is the
    `timestamptz` base type, where we report JDBC 4.2's
    `TIMESTAMP_WITH_TIMEZONE` and pgjdbc reports `TIMESTAMP`.
  - [x] `jdbc4/jdbc41/SchemaTest` (22) -- **all fixed 2026-07-27.** Every test in
    the class failed in its teardown, on `setSchema(null)` throwing NPE; and a
    schema name was spliced into search_path unquoted, so one with a space was
    rejected and a mixed-case one silently pointed elsewhere.
  - [ ] `jdbc4/ArrayTest` (6 of 12 left): the codec-less array read is fixed, so
    what remains is the compat layer wrapping those text elements as `PGobject`,
    plus `box[]` encoding (both in `docs/follow-up.md`) and one case where we
    accept a Java array for `Types.ARRAY` that pgjdbc rejects.
  - [ ] `ColumnSanitiserDisabledTest` (9 -- expected, we always sanitise; confirm
    and annotate rather than fix).

  **Still moving -- mixed triage, one by one.** These shrink whenever attention
  lands on them:
  - [ ] `PreparedStatementTest` (35; was 42, then 59 on 2026-07-22). The numeric
    `setObject` conversions are done; what is left includes multi-statement
    prepared SQL (6), Infinity/NaN as BigDecimal (8), and singletons.
  - [ ] `ResultSetTest` (19; was 20, then 57). Six of those reflect into a
    pgjdbc private field (`columnNameIndexMap`) and are bucket A, not a gap --
    reclassify rather than chase. The rest: a closed result set must throw (2),
    `getByte` range state (2), fetch size after execution (2).
  - [ ] `Jdbc3CallableStatementTest` (5; was 23). The executeUpdate cluster is
    done; what remains needs N3.9 (CALL on a procedure) and two
    parameter-count validations.
  - [ ] Batch residue (18: `BatchExecuteTest` 10, `BatchDeadlockTest` 8) -- the
    tail of a cluster that was 194.
  - [ ] `DatabaseMetaData` residue. Overlaps N3.11.
  - [ ] The long tail outside the named clusters.

  **Feature-gated -- these have not moved at all since 2026-07-22, because each
  needs a milestone, not triage.** Do not spend triage time here:
  - [x] Large-object-backed `Blob`/`Clob` -- **done 2026-07-27.** An `oid` column
    now yields a Blob/Clob that reads `pg_largeobject` on demand; bytea and text
    keep the in-memory form, so the two coexist and nothing that worked changes.
    `Jdbc3BlobTest` went to zero and `BlobTest` dropped 6; the 14 `BlobTest`
    cases left are a null/createBlob gap, an unbounded-stream length, and the
    compat `LargeObject` stream wrapper (`docs/follow-up.md`), none of them the
    Blob mapping.
  - [ ] `Jdbc3CallableStatementTest` (5; was 23) -- the rest is gated on N3.9
    (CALL on a procedure, which is not a function call).
  - [ ] `PreparedStatement64KBindsTest` (18) -- >64K parameter binds.
  - [ ] `UpdateableResultTest` (16) -- gated on N8.2 (updatable result sets).
  - [ ] `XADataSourceTest` (15) -- XA/pool lifecycle semantics.
  - [ ] `ArrayTest` (14), `XmlTest` (12).
  - [ ] `ByteStreamWriterTest` (13) -- reaches pgjdbc-internal API; likely a
    permanent exclusion rather than a fix. Decide and document which.

  - [x] Annotate the 102 excluded classes as in-scope vs deliberately-deferred
    (ssl/replication/xa) so the exclusion metric counts only in-scope classes.
    Done in `compat-suites/pgjdbc/EXCLUDED-CLASSES.md` (2026-07-25): 574 test
    methods total -- 249 test pgjdbc internals, 133 are features we do not ship,
    and **192 across 26 files are behavior we implement but are not measuring**.
  - [x] Burn down that in-scope 192 at the compile level. **Done 2026-07-26:
    170 unblocked, zero pending symbols**, per
    `compat-suites/pgjdbc/EXCLUDED-CLASSES.md`. The other 22 (five files) were
    misclassified and moved to bucket A -- each has pgjdbc's own implementation
    as its subject, which no other driver can supply. Two symbols needed a
    friend-not-public module seam rather than new behavior
    (`org.postgresql.client.jdbc.internal` exported to compat; core's
    `internal.jdbc` export widened to name it), since the knowledge already
    existed one layer down. `getQueryExecutor()` needed no decision in the end:
    its callers want three connection-level facts, not an engine, so it landed as
    a documented view with the execution path still unexported (ADR-0020). Expect
    some of the 170 to land as newly-*visible* failures; that is the point.
  - Refresh the baseline as clusters close so wins are locked in; the two
    held-out flakes (`MiscTest.singleThreadCancel`,
    `PreparedStatementTest.testSetFloatString`) need root-causing.
  The Hibernate suite (`compat-suites/hibernate`, 13713 passed / 111 failed of
  16030 as of 2026-07-25) is the second parity signal; jOOQ and Spring harnesses
  are planned (`docs/plans/test-vs-*.md`).

Exit: curated pgjdbc sample apps (and a Hibernate dialect) run with only the
driver coordinate changed; the suite failure count and in-scope exclusion count
are driven down to the annotated deliberate-deferral floor.

### N5 -- Faster than pgjdbc

Measure first, then optimize, then publish. No vanity numbers. The working plan
with per-lever detail is `docs/plans/performance.md`.

- [ ] **N5.1** Measurement: the macro half landed (`postgresql-client-bench`,
  pgbench-style workloads across native/compat/pgjdbc, reports committed under
  `docs/benchmarks/`). The **JMH micro-harness now exists** (`postgresql-client-bench-jmh`,
  a build-only module depending on core/protocol directly): per-call decode,
  encode, and frame reader/writer benchmarks, a runnable jar, a wiring smoke
  test, and a README covering the bytes/op GC-profiler recipe and the
  async-profiler runbook. First signal it surfaced: `timestampText` encode is
  a clear outlier (~1500 ns/op vs ~5-90 for the others), confirming the N5.7
  temporal-`encodeTextTo` suspect. The **committed bytes/op reference now
  exists** (`docs/benchmarks/micro-bytes-per-op-002.md`, which supersedes run
  001 and is extended by run 003), so the tracked KPI is in place. Still open under N5.1: using the harness to quantify N5.5, and
  capturing ns/op on a quiet, pinned machine (this box is not a controlled
  environment, so the reference deliberately omits timings).
- [x] **N5.2** Pipelined batch execution: windowed Bind/Execute runs bounded by
  count + an 8 MiB byte budget, chunk-atomic error semantics
  (`PgBatchException` -> `BatchUpdateException`), incremental per-set encode
  (no whole-batch materialization), per-type-profile parse runs, row-returning
  elements rejected per the JDBC contract.
- [x] **N5.3** Array-parameter batch rewrite (ADR-0014) + the multi-VALUES
  rewrite (ADR-0016), both opt-in, with failure-path clearing.
- [x] **N5.4** Protocol hot path: zero-copy frames (buffer/offset/length views)
  and a reused per-connection encoder drained straight to the transport.
- [x] **N5.5** Binary fast-path throughput: decoders are done (stable scalars,
  numeric base-10000, arrays), and the win is now quantified. The JMH scalar
  matrix covers both wire formats for every type it measures, each pair
  self-verified to decode to the same value: binary saves 3.3-6.7x allocation on
  the fixed-width types (int4/int8/float8/uuid/date collapse to 16-32 B, just the
  boxed result) and 1.3-1.5x on numeric/timestamp, which keep their cost in both
  formats because both build a BigDecimal/LocalDateTime regardless.
  `docs/benchmarks/micro-bytes-per-op-002.md`.
- [ ] **N5.6** Differential value-level harness vs libpq/pgjdbc (identical
  queries, diff decoded values/types). The compat-suites already deliver the
  JDBC-surface half of this intent.
- [ ] **N5.7** Write-side allocation cluster (~2-2.8x pgjdbc at last
  measurement). Read-side reuse (cached codec context, reused
  encoder/frames/rows, memoized cache keys, interned command tags, O(1) column
  lookup) already landed. Open, in leverage order:
  Landed since: write-through array and interval text encoders, a byte-level
  array text parser, and binary parameter encoders for numeric and uuid (P1/P2/P4).
  - [ ] Statement-held parameter arrays / per-execute churn in
    `ParameterEncoder` (`new Object[count]` per execute, two sites).
    **Blocked, needs a redesign, not tuning.** Pooling those arrays would
    corrupt `executeMultiStatementBatch`, which resolves every chunk up front
    and holds all their `Deferred`s live at once -- silently, as wrong data.
    And there is no trustworthy KPI for this path yet: it is package-private so
    the JMH harness cannot reach it, and a hand-rolled probe moves 24-56 B/op
    between runs of identical code because escape analysis fires
    inconsistently. Measured cost and both ways out: `docs/follow-up.md`.
  - [x] Write-through temporal text encoders -- **partly done and partly
    withdrawn.** `PgInterval` got `encodeTextTo` (P2). The rest is deliberately
    not being done: the premise here ("the insert workload is the prime
    suspect") was disproven by the JMH harness, which showed temporals bind
    *binary*, so their text-encode path is not on the parameter-bind path at all.
  - [x] Cached rewrite templates for the batch rewrites. Both rewrites resolve
    their template once per statement, the multi-values path caches its chunk
    SQL per row count, and the array path now lexes its rewritten SQL once
    (it needs no key: an array rewrite's text does not vary with batch size).
  - [x] Verify with the deterministic bytes/op KPI per commit -- reference
    committed; the recent perf/test commit pairs follow this.
- [ ] **N5.8** Deferred read-path structural follow-ups (from the allocation
  waves; each needs a measured justification). The measured top target is now
  byte-level `decodeText` on the scalar codecs: array text decode still costs
  ~85 KB/op at size 1000, and the residual is the per-element `String` each
  scalar codec materializes via `AbstractCodec.asText`.
  - [ ] Pool `SimpleRow` per connection (the safe subset of stream pooling;
    pooling the whole stream changes misuse behavior and stays rejected).
  - [ ] A no-row core execute helper that drains straight to
    `CommandComplete` for known command-only executes, skipping the stream
    object.
  - [ ] Direct-to-`OutputStream` COPY OUT (avoid the per-chunk `byte[]` from
    `CopyData.decode`).
  - [ ] Cache the bounded-fetch `Execute("", fetchSize)` across
    `PortalSuspended` resumptions.
- [x] **N5.9** Reuse the pipelined batch's named statement across
  `executeBatch` calls. Landed 2026-07-11: batch runs share the
  prepared-statement cache (same key and `prepareThreshold` promotion as
  `executeCached`); a promoted (SQL, profile) binds its cached statement with
  no Parse and no Close on the wire. Promotion happens on a call's first run
  (chosen while idle, so the prepare exchange can run); later heterogeneous
  runs reuse hits and count uses client-side. A cached statement failing
  0A000/26000 is invalidated so the next call re-prepares. The error path's
  best-effort Close round trip (analysis-011 F3) is gone: a failed per-call
  statement's name joins the deferred-deallocation queue and flushes at the
  next idle boundary (nothing lingers past it; rollback covers the
  FAILED-transaction case).

Exit: a committed, reproducible benchmark report shows parity-or-better on
every measured path and a decisive win under high virtual-thread concurrency.

### N6 -- Smarter and easier (beyond pgjdbc)

- [ ] **N6.1** Observability side modules (C22.2): OpenTelemetry tracing +
  Micrometer metrics over the event SPI.
- [ ] **N6.2** Resilience (C22.3): failure-injection and
  protocol-violation/resource-exhaustion hardening; polish savepoint-based
  autosave/retry. Includes the optional debug-mode connection owner guard
  (concurrent misuse is currently caught only by the busy/listening flags).
- [ ] **N6.3** Native ergonomics: type-safe row mapping -- implement ADR-0018
  (composite -> Java `record`, enum -> Java `enum`, `registerComposite`/
  `registerEnum`); fluent result adapters; best-in-class error UX.
- [x] **N6.4** First-class pipelining ergonomics in the native API (the general
  half of C11.4; async-free, virtual-thread driven). Landed 2026-07-11 as
  ADR-0019. Durable notes:
  - Layering as designed: `PipelinedExchange` (package-private engine) with
    two facades -- `executeBatch` unchanged in behavior (8 MiB budget, safe
    because batch responses are row-free; zero per-row allocation kept, N5.7)
    and the public `PgPipeline` (queue/sync/flush/close + strict-FIFO
    `PgPipelineStatement.results()`), whose budget is 64 KiB because pipelined
    statements stream rows back and the blind write must fit kernel socket
    buffers.
  - Explicit `Sync` placement is the public error boundary (section = implicit
    transaction in autocommit; failing section skips to its Sync, recovery
    Sync injected when none was queued). The bulk-bind form landed as
    `queueBatch -> PgPipelineBatch.counts()` (window-sized internal chunks,
    zero per-set allocation, A9-F2 run splits).
  - First consumer landed: plain `Statement.executeBatch` pipelines in
    128-entry windows, one Sync per window, window read before the next is
    queued (window-atomic failure contract; `JdbcBatchIT` updated). Measured
    512 heterogeneous entries: 857 ms (old loop) -> 25 ms, pgjdbc at 22 ms;
    pgjdbc's failure data-outcome matches (see ADR-0019 Consequences).
  - Out of scope, tracked in ADR-0019: fetch-size/PortalSuspended in
    pipelines, COPY, statement-cache/prepared handles, per-section autosave.
  - Sequencing: N5.9 (named-statement reuse across `executeBatch` calls +
    piggybacked `Close` on errored runs) stays on the batch facade and did
    not wait for this item.
- [ ] **N6.5** Multi-host/failover polish (CI coverage) and richer
  pooler-compatible-mode policing (ADR-0013 open question).
- [ ] **N6.6** JSON: implement ADR-0017 (`PgJson` marker type + codec +
  `Row.getJson`); the Jackson/JSON-P binding stays an optional side module.
- [ ] **N6.7** A small, stable extensibility SPI: consolidate custom codecs,
  transport/socket policy, TLS-material loading, the event SPI, the
  `AuthenticationProvider`, and row mapping into one documented, versioned
  surface.

Exit: observability modules published and demoed end-to-end; resilience suite
in CI; at least two "pgjdbc can't do this cleanly" capabilities documented.

### N7 -- 1.0 release

- [ ] **N7.1** Reproducible builds, signing, Maven Central (C24.8); semver +
  changelog. The reproducible `project.build.outputTimestamp` is set; GPG
  signing, Central deployment wiring, and the semver/changelog policy remain.
- [ ] **N7.2** Javadoc, user guide, docs site (C24.6); migration-from-pgjdbc
  guide.
- [ ] **N7.3** Pre-1.0 API lockdown; finalize `module-info` surfaces; expanded
  fuzzing (C24.5). **The API lockdown itself is done** (2026-07-28): the surface
  is enumerated and enforced, the behavioral types are interfaces, the
  protocol-type seam is decided and pinned, and the transient-row contract has a
  runtime check. What remains under this item is expanded fuzzing (C24.5) and the
  binary-compatibility gate, which needs a first published artifact (N7.1).
  - [x] Promote a real interface over `CoreConnection` (or bless the class and
    split it internally) -- the concrete class is the de facto public API. Done
    2026-07-26 (ADR-0020): `PgConnection` carries the native API, `PgPreparedStatement`
    does the same for `CorePreparedStatement`, and both implementations are
    package-private. `docs/api-surface.md` is the enumerated surface and
    `ApiSurfaceManifestTest` enforces it.
  - [x] Interface-back the remaining behavioral types (ADR-0020 section 6). Done
    2026-07-27: `PgPipeline`, `PgPipelineBatch`, `PgPipelineStatement`,
    `PgCopyInStream`, `PgCopyOutStream` and `PgLargeObject` are interfaces with
    package-private `Core*` implementations. This was the item with a deadline --
    narrowing a concrete class after publishing is a breaking change -- so it is
    done before N7.1 ships anything.
  - [x] Decide the protocol-types-on-the-public-surface question. Settled for the
    *core API*: the protocol-typed accessors (`backendKeyData`, `transactionStatus`,
    `channelBindingData`) are deliberately off `PgConnection`, since putting them on
    it would place the `jdbc -> core -> protocol` layering on the public surface;
    `backendProcessId()`/`transactionStatusCode()` answer the same questions without
    the dependency. Settled 2026-07-28 for the rest: `requires transitive` stays,
    because the codec and authenticator SPIs exist to read and write wire bytes and
    wrapping the buffer types would put an indirection on the hottest write path to
    buy a layering the SPIs contradict. Five protocol types reach the surface and
    `ProtocolTypeExposureTest` pins exactly which, naming the offending member when
    a sixth appears. ADR-0020 records it.
  - [x] A debug-mode epoch check for the transient Row/ByteSlice contract
    (was enforced by comment only). `-Dorg.postgresql.client.checkRowLifetime=true`
    wraps each handed-out row so a read after the cursor advanced throws instead of
    silently returning another row's values; off by default, so the hot path is
    unchanged. The whole core suite passes with it on -- and turning it on found a
    real internal cast that had to be fixed.
  - [x] Grow the wire corpus with the missing extended-query/COPY/SASL fixture
    categories (C2.13/C2.14), captured 2026-07-28 from a real PostgreSQL 17
    through a byte-tee proxy -- the server's own bytes, so the corpus keeps its
    founding property of being independent of our encoder. Backend direction
    only, and valid backend fixtures are now decoded rather than merely framed.
    Still absent, for want of a source: `ParameterDescription` (needs a
    Describe-statement round trip) and PgBouncer/proxy paths.

Exit: signed, reproducible 1.0 artifacts on Maven Central with complete docs
and a stable public API.

### N8 -- Advanced / optional (post-1.0)

- [ ] **N8.1** Physical + logical replication (C21.1/C21.2).
- [ ] **N8.2** Advanced JDBC depth: deeper scrollable/updatable result sets,
  deeper XA/`ConnectionPoolDataSource`, full `CallableStatement`. (The XA
  xid-tracking correctness work already landed.)
- [ ] **N8.3** LOB-style single-large-value streaming (ADR-0005/0008 open
  question).
- [ ] **N8.4** GSSAPI/Kerberos/SSPI/OAUTHBEARER auth (currently out of scope;
  revisit on demand).

### Sequencing rationale

1. **N1+N2 first, always.** Being "the best" with known bugs and no CI is not
   credible.
2. **N3 before N4/N5.** Breadth is what lets real apps run at all; drop-in
   compat and speed only matter once the app works.
3. **N5 measure-first.** Commit the benchmark harness early; chase only the
   optimizations the numbers justify.
4. **N6 is the moat**, but worthless on an unstable base.
5. **N7 gates on N3+N4+N5, not N6.**

---

## Cross-cutting concerns (apply throughout)

- **Encoding:** force UTF8 by default; honor runtime `client_encoding` changes;
  map to a Java `Charset` (fail-loudly work tracked in N1.19).
- **Async messages are central:** the executor accepts `NoticeResponse`/
  `ParameterStatus`/`NotificationResponse` at any valid protocol point.
- **Secret handling (ADR-0010):** clearable at our boundaries; redact URLs;
  never log secrets; no heap guarantee.
- **Untrusted server input:** pre-read message cap (default 1 GiB, ADR-0008);
  decoders never crash/over-allocate.
- **Thread-safety:** a connection is single-threaded per logical use; no
  built-in pool. `ReentrantLock`, never `synchronized` across I/O.
- **Streaming, pull-first (ADR-0005):** core never buffers a whole result set;
  the JDBC default materializes by deliberate choice.
- **Capability gating (ADR-0004):** version-dependent features check
  capabilities.
- **Pooler awareness (ADR-0013):** features that rely on session state document
  their behavior under transaction pooling.
- **Logging:** SLF4J API only; protocol module log-free.

## Notes from the audit rounds (durable knowledge)

The `docs/analysis*.md` series (eleven review rounds, 2026-06-29 through
2026-07-10) has been deleted; git history retains the full texts. Everything
still actionable is a numbered item above. The durable non-task knowledge:

**PostgreSQL server / wire-protocol facts**

- A mid-stream server error surfaces on `next()` when the consumer is still
  reading; a pending `ErrorResponse` captured while `close()` drains is thrown
  by `close()` after releasing the connection (analysis-004 F1), so a trailing
  error is never silently lost.
- `search_path` is not `GUC_REPORT`: the server never reports it via
  `ParameterStatus`, so the driver tracks it client-side; PostgreSQL 9.3+
  re-parses cached plans on `search_path` change, which backstops changes the
  client cannot see.
- Prepared-statement parameter-type OIDs are fixed at `Parse` time; declaring
  different OIDs (or none) below vs above the prepare threshold silently
  changes query semantics -- hence the encode-once, declare-everywhere design.
- `time '24:00:00'` is a legal value (86400e6 micros) exceeding
  `LocalTime.ofNanoOfDay`; map to `LocalTime.MAX` (pgjdbc parity). BC year 1 is
  ISO year 0.
- Binary `oid` is 4 bytes (unsigned); int8 is 8 -- codecs must not share a
  width. Binary numeric is base-10000 digit groups.
- Count fields are 16-bit: parameters cap at 65535 and encoders must reject
  larger counts rather than truncate.
- Protocol 3.2 (PG18) made the `BackendKeyData` secret variable-length
  (4..256); middleware may use its own opaque keys, so the upper bound is not
  enforced and cancel keys are never reinterpreted.
- RFC 5929 `tls-server-end-point`: MD5/SHA-1 certificate signature algorithms
  are upgraded to SHA-256 for the channel-binding hash.
- Unix sockets have no `SO_TIMEOUT`; bounded reads need a non-destructive
  non-blocking poll (a `Selector` would pin a virtual thread).
- JDK `BufferedOutputStream` and `SSLSocket` app streams use `synchronized`
  internally and can pin virtual threads on JDK 21-23 (resolved by JEP 491 on
  24+); the driver writes whole batches through one lock and dropped
  `BufferedOutputStream` entirely.

**pgjdbc behavior facts (parity targets)**

- Default result sets materialize; cursor (streaming) mode engages only with
  autocommit off + forward-only + fetchSize > 0. pgjdbc's materialized rows are
  raw `byte[][]` decoded lazily per getter -- the model our JDBC layer now
  matches.
- `getObject` returns `java.sql.Timestamp`/`Date`/`Time` (JDBC Appendix B);
  java.time is reached via `getObject(col, Class)`.
- pgjdbc refuses `standard_conforming_strings=off` at connect; throws on
  out-of-range `getByte`/`getShort`; folds DETAIL/HINT into the exception
  message; `getDriverName()` is load-bearing for dialect autodetection.
- Reading a refcursor means `FETCH ALL IN "<name>"` on the same connection,
  wrapped as a ResultSet (materialized so it survives a commit).
- pgjdbc reuses its named batch statement across `executeBatch` calls past the
  prepare threshold (see N5.9).
- pgjdbc cancels over the same SSL configuration as the main connection.

**Verified non-findings (checked and cleared; do not re-investigate)**

- `TCP_NODELAY` is set; extended-protocol sequences are batched into one
  write; the read buffer is reused; connect/auth is RTT-bound, not CPU-bound.
- `require_auth` gates the mechanism in the orchestrator before the
  authenticator runs (defense in depth); `AuthenticationContext` is
  client-authoritative (nothing in it is server-spoofable -- correct for IAM
  token signing); SCRAM server-signature verification is enforced.

**Deliberately accepted limitations (documented, not bugs)**

- Pooled logical handles do not reset session state between handles (pgjdbc
  parity).
- numeric NaN/+-Infinity have no `BigDecimal` form: `getBigDecimal` throws;
  `getString`/`getObject` render the text form.
- `money` decodes wrong under a non-C `lc_monetary` (documented codec
  limitation).
- The `{fn ...}` escape table is deliberately small; unknown escapes are
  rejected.
- Unknown parameter types fall back to `toString()` + server inference.
- Protocol message records with `byte[]` components use identity equality
  (documented in the message `package-info`).
- Core is minimal-dependency, not zero-dependency; the zero-dep guarantee
  belongs to the protocol module alone.

**Performance measurement method (for N5 work)**

- bytes/op from the macro bench is deterministic -- the primary allocation KPI;
  JMH for per-call CPU (macro noise is ~3-5%); async-profiler flame graphs to
  attribute sites. One lever per commit, with the before/after number.
- Gauge meanings: `update` = fixed per-execute overhead; `select-rows` =
  per-row decode; `types` = typed getter/conversion cost.
- Milestone targets: `update` < 500 B/op, `select-1` < 900, `prepared` < 1000,
  `select-rows` < 500; no throughput regression; full suite (incl. PgBouncer
  ITs) green.
- Do not optimize: the compat layer (allocation-equivalent to native), SQL
  parsing for prepared workloads (construction-time), or unavoidable
  user-visible allocations (`getString`, temporal objects).

## Open questions to revisit (track as new ADRs when decided)

1. Single large-value (LOB-style) streaming beyond row streaming (ADR-0005) and
   pre-read size limits (ADR-0008).
2. JSON binding module (post-ADR-0017): Jackson vs JSON-P binding shape.
3. How rich pooler-compatible mode should be (which features to actively police
   vs document).
4. Does the ongres SCRAM client emit `gs2-cbind-flag='y'` when the client
   supports channel binding but the server offered only non-PLUS mechanisms?
   (Determines whether `channelBinding=prefer` gives downgrade *detection*;
   not resolvable from this repo -- needs a library-source read or a captured
   exchange.)
5. Does ongres scram-client 3.4 copy/retain the password `char[]` internally?
   (Needs a library-source read or a heap test; affects the ADR-0010 story.)
6. Does the server accept 5-digit-year date text (`10000-01-01`) as we emit it
   on encode? (Needs an IT; pairs with the N1.21 BC-encode fix.)
7. RESOLVED (ADR-0009 amendment, 2026-07-28): the default `sslmode` stays at
   libpq parity and the plaintext credential is gated instead; the opt-in
   strict profile remains N2.13.

## Out of scope (for now)

- **Built-in connection pool.** Core ships reset/validate/liveness primitives
  for external poolers; no bespoke pool.
- **Async/reactive API.** Virtual threads make it unnecessary (ADR-0001).
- **GSSAPI/Kerberos, SSPI, OAUTHBEARER authentication** and **GSS transport
  encryption.** Decoded for clean errors only (ADR-0004).

## References (decisions lean on these)

- PostgreSQL protocol: overview, message flow, and message formats (current
  docs, v18 / protocol 3.2, incl. variable-length cancel keys).
- PostgreSQL SASL authentication (SCRAM, channel binding, OAUTHBEARER).
- PostgreSQL libpq connection docs (`sslmode`, `sslnegotiation=direct`,
  `require_auth`, multi-host/Unix-socket URIs, `.pgpass`, service files).
- pgJDBC docs (connection properties, `ssl=true` semantics, prepared-statement
  cache and query-mode knobs).
- Oracle Java 21 virtual threads (pinning and `ReentrantLock` guidance).

## Suggested commit message convention

`<area>: <imperative summary>` where area is one of `protocol`, `core`, `jdbc`,
`build`, `docs`, `test`. Plaintext ASCII, no AI attribution trailers.
