# pg-java Implementation Plan

This is the master, step-by-step plan for building pg-java from nothing to a
full-featured, PostgreSQL-specific driver with a JDBC layer on top.

## How to use this document

- Every numbered item (C0.1, C1.1, ...) is intended to be **one atomic commit**.
- A few items are genuinely large and are tagged **(epic)**: they will subdivide
  into several commits in practice. The "one commit" rule is the default, not a
  straitjacket for those.
- Items are ordered so each builds on the ones before it. Within a phase, some
  items are independent and can be reordered or parallelized; cross-phase order
  is mostly load-bearing.
- The earliest commits have no tests (there is nothing to test yet). From the
  first commit that introduces testable behavior onward, every commit must keep
  the build green and ship its own tests. Annotations:
  - `(no tests)` scaffolding/decision/config only.
  - `(unit)` pure unit tests, no server required.
  - `(it)` integration tests against a real PostgreSQL (Testcontainers).
- Checkboxes track progress. Update them as commits land.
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
3. **Strict layering.** `pg-java-jdbc` -> `pg-java-core` -> `pg-java-protocol`.
   No reverse or cyclic dependencies. JDBC types (`java.sql.*`) never leak below
   the JDBC module. Optional integrations (JSON, OpenTelemetry, Micrometer) live
   in their own side modules, never in core.
4. **Minimal dependencies.** `pg-java-protocol` stays dependency-free.
   `pg-java-core` takes only carefully chosen runtime deps (SCRAM, and SLF4J as
   the logging API). Dependency licenses must be compatible with the PostgreSQL
   License (verified in Phase 0).
5. **Streaming, pull-first.** The fundamental query primitive is a pull-based
   cursor that advances one row at a time and never buffers the whole result set.
   Callback (`forEach`), `map`, `collect`, exactly-one, etc. are adapters built
   on top. This maps cleanly onto JDBC `ResultSet.next()` and onto extended-query
   portals. See ADR-0005.
6. **Secrets are clearable at our boundaries; never logged.** Core APIs accept
   clearable secrets (`char[]`/`byte[]`/suppliers). The JDBC boundary, where a
   `String` password is often unavoidable, converts to a clearable form as early
   as possible and redacts password-bearing URLs. Driver-owned copies are
   cleared after use; outbound auth buffers are cleared after flush where
   feasible. We make no promise that the Java heap never transiently contains a
   password. Nothing is ever logged that reveals a secret. See ADR-0010.
7. **Server bytes are untrusted.** Decoders never crash or over-allocate on
   malformed input; oversized payloads are rejected pre-read against optional,
   configurable size limits (default unlimited). The protocol layer is fuzzed.
8. **Fidelity in errors.** Surface full PostgreSQL error/notice fields
   (SQLSTATE, severity, message, detail, hint, position, schema/table/column,
   constraint, file/line/routine).
9. **Secure modes are first-class.** TLS, channel binding, hostname verification,
   and downgrade protection are first-class and safe when selected. The shipped
   *default* remains libpq-compatible opportunistic TLS (`sslmode=prefer`, no
   validation, silent plaintext fallback) unless the caller opts into a verify
   mode; "secure by default" is a deliberate product choice not yet made
   (analysis-006 recommendation; see ADR-0009 status note and N2.1). See ADR-0009.
10. **Plaintext ASCII only** in all source, docs, comments, and commit messages.

## Architectural decisions (ADRs, recorded in Phase 0)

### ADR-0001: I/O and concurrency model

**Decision: codecs-only sans-I/O + a pluggable blocking transport, no Netty,
virtual-thread friendly. No async/reactive API.**

- The **codecs** (framing, message encode/decode) are sans-I/O and pure in
  `pg-java-protocol`. The **orchestration** is ordinary blocking code in
  `pg-java-core` on a `Transport`; it is not a pure state machine, though it
  explicitly tracks protocol state.
- **Virtual-thread friendly, not virtual-thread powered.** In normal use the
  caller's thread blocks in driver calls. On Java 21+ that thread may be virtual;
  the driver must not pin it. Discipline (required throughout): never hold a
  `synchronized` monitor across a blocking I/O call; use `ReentrantLock`. Avoid
  thread-locals for per-call state on hot paths. A CI test asserts non-pinning
  (`-Djdk.tracePinnedThreads`).
- **Scaling honesty.** Virtual threads remove client-side *thread* cost; they do
  not remove per-connection socket/buffer memory, and they do nothing about
  server-side connection limits and per-session cost, which are the real ceiling
  on database connection counts. We claim "threads are not the client-side
  bottleneck," not unlimited connections.
- **No async/reactive API.** A non-blocking API would be a second code path for
  no real benefit here. Were it ever reconsidered, only the byte-level codecs
  would carry over; the blocking orchestration would need an async rewrite.
- **No Netty / no NIO event loop.** They would couple core to a foreign buffer
  and threading model that virtual threads make unnecessary.
- We are explicitly **not** building a full sans-I/O protocol state machine
  (h11/hyper style): it imposes an awkward internal API and is the biggest design
  risk for a blocking-first driver.

### ADR-0002: Module boundaries and dependency policy

- `pg-java-protocol`: pure wire codecs + framing. No orchestration, no I/O, no
  JDBC, zero runtime dependencies.
- `pg-java-core`: transport, orchestration, authentication, type system,
  executor, public native API, connection lifecycle (no built-in pool). Runtime
  deps limited to SCRAM (ongres) and the SLF4J API.
- `pg-java-jdbc`: `java.sql.*` implemented on `pg-java-core`, including the SQL
  rewrite/parse layer.
- Optional side modules (not core): JSON adapters, OpenTelemetry/Micrometer
  metrics-and-tracing bindings.
- Logging via the SLF4J API only (no bundled binding). The protocol module stays
  log-free.
- `module-info.java` is added per module as its surface stabilizes (protocol
  after Phase 3, core before the JDBC module, jdbc in its own phase), not
  retrofitted at the end.

### ADR-0003: Testing strategy

- Unit tests (JUnit 5) in each module; protocol/orchestration tests use in-memory
  transports and **ground-truth golden fixtures** captured from libpq/Wireshark/
  psql (not hand-derived from the same reasoning that wrote the encoder).
- A **programmable mock PostgreSQL server** (test-only) drives auth edge cases,
  protocol-version negotiation, protocol violations, and server-closes-mid-query.
- Integration tests use Testcontainers + a PostgreSQL image via the Failsafe
  plugin in a dedicated profile (a normal `mvn test` does not require Docker).
- **Negative TLS matrix** is first-class: `verify-full` rejects hostname
  mismatch; expired/untrusted certs fail closed; `channelBinding=require` refuses
  a downgrade.
- **Differential testing** vs libpq/pgjdbc: identical queries, diff values/types.
- A **PostgreSQL version matrix** in CI: currently 18, 17, 16, 15, 14, plus
  optional dev/beta (19). Includes at least one PgBouncer transaction-pooling job.
- Decoders get fuzz/property tests; a load test asserts no virtual-thread pinning.

### ADR-0004: Compatibility contract (versions, protocol, defaults)

- **Supported servers:** the **maintained matrix** -- exercised on every CI build -- is
  majors 18/17/16/15/14, plus optional dev/beta. Beyond that the driver is
  **capability-gated down to PostgreSQL 9.1**: version-dependent behavior checks a
  capability set (see below) and the IT harnesses skip features an older server lacks via
  `assumeServerAtLeast`, so the suite runs green against any 9.1-18 image driven through
  `scripts/run-integration-matrix.sh` (verified on demand; not in the default CI matrix).
  9.0 and 8.4 are deferred -- no official Docker images ship for them, so a pre-9.1 leg
  needs a pinned or self-built image.
- **Protocol version policy (default 3.0):**
  - `protocolVersion=3.0` is the **default**, for maximum compatibility with old
    servers and protocol-aware middleware. libpq still defaults to 3.0, and some
    servers/proxies reject an unsupported minor version rather than negotiate
    downward (the PgBouncer negotiation bug is why protocol 3.1 was skipped).
  - `protocolVersion=latest` opts into requesting 3.2 and handling
    `NegotiateProtocolVersion` fallback.
  - `protocolVersion=3.2` is available for direct PG18+ deployments.
  - The **decoder always supports variable-length `BackendKeyData`** (protocol
    3.2 / PG18 made the secret 4..256 bytes; 3.0 always used 4 bytes).
  - Cancellation sends the key form appropriate to the **negotiated** protocol
    (see C14.1); unknown/middleware keys are preserved as raw bytes, never
    reinterpreted.
  - CI exercises both the 3.0-default and the 3.2-latest paths.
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
- **Status note (analysis-007, F10a -- RESOLVED):** the supported-version floor above (14)
  had drifted -- the IT harnesses and version-gated behavior already targeted down to
  **PostgreSQL 9.1** ("core: raise extra_float_digits on pre-12 servers", "jdbc: skip the
  array batch rewrite on servers without multi-arg unnest") without an ADR update. Fixed in
  N1.13/A7-F10 by rewriting the "Supported servers" contract above to name both tiers
  explicitly: the maintained CI matrix stays 14-18, and the capability-gated compatibility
  floor is documented as 9.1 (features older servers lack are skipped via
  `assumeServerAtLeast`; 9.0/8.4 deferred for lack of official images). The contract now
  matches the code and the 9.1-18 matrix that `scripts/run-integration-matrix.sh` exercises.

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
  row; the full result set is never buffered. The `Row` is transient (may reuse
  backing buffers) and is valid only until the following `next()`; consumers that
  retain data copy it out.
- This maps directly onto JDBC `ResultSet.next()` (no background reader, no
  whole-result buffering) and onto extended-query portals (a portal is a
  ready-to-execute statement that `Execute` can fetch from in bounded batches).
- **Connection-busy contract:** while a result stream is open the connection is
  busy; the application must drain or `close()` it before issuing the next
  query. `close()` drains/discards remaining rows (or closes the portal) and
  restores the connection to a clean, reusable state.
- **Adapters built on the cursor:** `forEach(RowConsumer)`, `map`, `collect`
  to `List`, exactly-one / at-most-one, `count`. They copy row data out as
  needed. No adapter introduces a second read path.
- **Scope boundary (large rows vs large result sets).** The cursor solves large
  result sets (many rows). A single enormous value (one multi-hundred-MB column)
  is still materialized by its codec; pre-read size limits (ADR-0008) decide
  whether to read it at all. LOB-style single-value streaming is an open question.

### ADR-0006: Public native API design

- Design the surface as a deliberate unit before the executor hardens: the
  connection/client type, configuration entry point and builder, the pull
  `PgResultStream`/`Row`, result summary, and the exception tree. Define them as
  interfaces with no implementation first.
- Let known JDBC needs (pull semantics, per-row lifetime, generated keys, param
  typing) inform these shapes now, so the JDBC layer is a thin adapter later.
- Names read naturally for PostgreSQL users and do not mirror JDBC. Blocking
  signatures; no async anticipation (ADR-0001).
- API-review checkpoints after the simple path (Phase 9) and after the extended
  path (Phase 11).

### ADR-0007: Exception and warning model

- **Unchecked is a deliberate product choice** (not just convenience): database
  operations are failure-heavy, and checked exceptions everywhere would be
  hostile to the native API's ergonomics. The cost is that callers must opt into
  catching; the typed hierarchy makes that practical:

  ```java
  try (PgResultStream rs = conn.execute(sql, params)) {
      while (rs.next()) { ... }
  } catch (PgIntegrityConstraintException e) {   // SQLSTATE class 23
      ...
  } catch (PgConnectionException e) {            // connection lost / refused
      ...
  }
  ```

- `PgException` (unchecked) root, carrying full PostgreSQL error fields; subtypes
  derived from the SQLSTATE class (connection, integrity-constraint, syntax,
  transaction-rollback/serialization, insufficient-resources, etc.) so callers
  branch without string matching. Connection/config/TLS/auth failures get
  dedicated subtypes. Defined early because TLS/auth need it before the executor.
- Notices and `SQLWarning`-equivalents are a separate non-fatal channel delivered
  via the event SPI / accessible on the connection; they never throw.
- The JDBC layer maps `PgException` to the appropriate `SQLException` subtype.

### ADR-0008: Buffer and memory management

- Per-connection read/write buffers are heap `byte[]`/`ByteBuffer` (not direct),
  to avoid native-memory blowup across many connections; sizing and growth are
  bounded and configurable.
- **Large single values are unavoidable** (a field length is an int32, up to
  ~1 GB) and are not streamed; the codec materializes them. Memory is bounded in
  two tiers: the **message-length cap is the pre-read allocation guard** -- the
  incoming message length prefix is checked before any buffer grows, so an
  oversized frame fails fast instead of allocating gigabytes (default 1 GiB, N2.2).
  The **optional per-value cap is a fail-fast policy check**, not a second pre-read
  guard: a `DataRow`'s columns are zero-copy slices of the already-message-capped
  frame, so `maxSingleValueLength` is checked as each column is exposed (N2.11),
  rejecting an over-large value without ever having allocated beyond the message cap.
- **Defaults: the message cap is 1 GiB (N2.2); the per-value cap is unlimited.**
  Applications expecting hostile/buggy servers, or wanting fail-fast on
  unexpectedly large rows, tighten either limit; `UNLIMITED` remains an explicit
  opt-in for the message cap.
- Buffers are reused across messages where clarity allows; big transient
  allocations are released promptly.
- **Status note (analysis-006, F7 -- RESOLVED):** the *message-length* cap is enforced
  pre-read (N2.2), but the *per-value* cap is only a **post-frame policy check**:
  `PullResultStream.next()` rejects an oversized column after the whole `DataRow`
  frame has already been buffered (values are zero-copy slices bounded by the message
  cap). RESOLVED as a doc downgrade (N1.12/F7): this post-frame check is the intended
  design, not a defect -- the message cap is the allocation guard, and moving per-value
  enforcement earlier would buy nothing while the frame is already bounded (see N2.11,
  which shipped exactly this fail-fast semantics). The ADR-0008 "Large single values"
  bullet above is corrected to describe the two tiers accurately rather than implying a
  per-value pre-read guard.
- **Status note (analysis-007, F7 -- RESOLVED):** the "big transient allocations are
  released promptly" clause now holds. A shrink-on-idle policy releases both per-connection
  buffers once a large message is drained: `PgWriteBuffer.reset()` drops a buffer grown past
  1 MiB back to 64 KiB, and `FrameReader.shrinkIfIdle()` does the same for the inbound buffer
  when fully consumed, called from `CoreConnection.onQueryComplete` via
  `WireChannel.shrinkReadBuffer()`. Fixed in N1.13/A7-F7.

### ADR-0009: TLS and transport security

- **`sslmode`** spectrum: disable, allow, prefer, require, verify-ca,
  verify-full (with the prefer/allow reconnect dance).
- **`ssl=true` semantics:** validate certificate AND hostname (pgjdbc behavior),
  not libpq's non-validating default for that spelling. Divergence documented per
  ADR-0004.
- **Direct TLS:** support `sslnegotiation=direct` (PG17+), starting TLS
  immediately and skipping the `SSLRequest` round trip; permitted only with
  `sslmode=require` or stronger.
- **Trust material:** system trust store or local CA file; client cert/key for
  mutual TLS; CRL support; SNI on by default; configurable TLS min/max version;
  a hook for a custom `SSLContext`/`SSLSocketFactory`.
- **Channel binding:** a `channelBinding` policy with `disable`/`prefer`/
  `require`; `require` refuses non-PLUS SCRAM (downgrade protection) and requires
  TLS, using `tls-server-end-point`.
- **`require_auth`-style policy:** require or reject specific authentication
  methods (e.g. forbid cleartext/MD5). MD5 is supported but documented as
  deprecated by the server; the knob lets deployments refuse it.
- **Status note (analysis-004):** the individual knobs above are implemented
  correctly, but the shipped **default is `sslmode=prefer` with a non-validating trust
  manager and silent plaintext fallback**, and cleartext auth is not gated on TLS -- so
  "secure by default" is not yet literally true. The ADR's language is now reconciled to
  describe the `prefer` default accurately (N2.1 done); shipping a stronger *default* remains
  a deliberate product choice, not yet made. The hard TLS gate for cleartext/bearer-token auth
  was deferred by N2.9 and is tracked in docs/follow-up.md (N2.9 section); a WARN now fires at
  the moment a password or MD5 digest is about to cross a plaintext channel (N2.12,
  analysis-004 F5).

### ADR-0010: Secret-handling boundary

- Core APIs accept clearable secrets (`char[]`/`byte[]`/`Supplier`), zero
  driver-owned copies after use, and clear outbound auth buffers after flush
  where feasible.
- The JDBC boundary, where `String` passwords arrive via `Properties`/URL,
  converts to a clearable form as early as possible and cannot erase the caller's
  `String`; password-bearing URLs are redacted in logs and `toString`.
- We make no promise that the Java heap never transiently holds a password; we
  minimize lifetime and exposure.
- **Status note (analysis-012, A12-M6):** the "clear outbound auth buffers after
  flush" clause is not yet implemented -- `PgWriteBuffer.reset()` discards without
  zeroing, so password-bearing auth payloads persist in the reusable per-connection
  encoder buffer until overwritten. Fix tracked in N1.17.

### ADR-0011: Type-system strategy

- **Force safe session defaults by default:** `client_encoding=UTF8`,
  `DateStyle=ISO`, `IntervalStyle=iso_8601` (with an opt-out for callers who must
  preserve server settings). This avoids parsing arbitrary text formats.
- **How they are enforced:** send them as `StartupMessage` parameters where the
  server accepts them (`client_encoding`, `DateStyle`, `IntervalStyle` are all
  startup-settable); otherwise fold into `options=-c ...`; verify via the
  resulting `ParameterStatus`, and re-assert with a post-auth `SET` if the
  reported value differs. If the server refuses or cannot honor a required
  setting, fail the connection with a clear error rather than silently decoding
  against a wrong assumption. A user-supplied value that conflicts with a forced
  default is rejected unless the opt-out is set, in which case the driver honors
  the user value and relaxes the corresponding decoding guarantee.
- **Conservative binary policy:** use binary format only for stable built-in
  types; fall back to text for complex/user-defined types, because binary
  representations for complex types may change across server versions and text is
  more portable.
- **typmod handling** for numeric/time/timestamp/varchar/bit; **unknown
  parameter typing** (especially untyped nulls; a `setString` policy choosing
  varchar vs unspecified); domain-over-array, array-over-domain, enum arrays,
  composite arrays.
- **Type-cache invalidation** after DDL and `search_path` changes; the cache is
  per-connection/per-database (user OIDs are not global).
- **Status note (analysis-007, F3/F4 -- RESOLVED):** (F3) user-type ARRAY decode
  (`enum[]`/`composite[]`/`domain[]`) now works -- `TypeCache.queryAndRegister` detects
  typcategory 'A' and registers an array codec over the resolved element codec
  (N1.13/A7-F3). (F4) the "invalidation after DDL" clause now holds for what a connection can
  observe: a same-connection DROP/ALTER TYPE/DOMAIN and DISCARD clear the type cache, joined
  by `reset()` and an explicit `CoreConnection.invalidateTypes()` (N1.13/A7-F4). The one gap,
  a same-OID `ALTER TYPE` on another connection, is documented as requiring reset/invalidate.

### ADR-0012: Prepared statement and query-mode policy

- **Query mode** knob (preferQueryMode-style): simple, extended,
  extended-for-prepared-only, or unnamed-only. Affects performance and pooler
  compatibility.
- **prepareThreshold:** do not server-prepare on first use; promote to a named
  server statement after N executions. Provide an unnamed-statement fast path and
  a fully disable-cache mode.
- **Cache:** per-connection LRU keyed by SQL + parameter types **and search_path
  sensitivity** (same SQL under a different `search_path` resolves different
  objects); memory budget by SQL text + metadata size; deallocation on eviction.
- **Failure semantics:** transparent re-prepare on "cached plan must not change
  result type" (0A000) after DDL; result-shape change handling.
- **Status note (analysis-006, F9 -- RESOLVED):** the shipped cache key was `SQL + '\0' +
  search_path` -- it **omitted parameter types** despite the "keyed by SQL + parameter
  types" language above, so ambiguous/typed-null SQL could bind differently across executions
  of the same text. Fixed under N1.13/A7-F1+A7-F2 (which escalated and subsumed this): the key
  is now `SQL + search_path + declared parameter-type OIDs` (`CoreConnection.cacheKey`), and
  the same OID vector both keys the cache and is declared in the `Parse` when a statement is
  promoted, so the same text with different parameter types resolves to distinct server
  statements. (unit: `StatementCacheParameterTypeTest`)
- **Status note (analysis-007, F1/F2) -- RESOLVED:** the fifth-round audit
  **live-reproduced** the consequence this ADR was written to prevent (`SELECT $1 + 1` with
  a bigint literal succeeding below the threshold then failing `out of range for type
  integer` on promotion; result types flipping int8->int4). Fixed in N1.13/A7-F1+A7-F2:
  `executeCached` encodes parameters once and threads the declared OID vector into both the
  cache key (`cacheKey(sql, parameterOids)`) and the promoted `Parse`
  (`prepare(sql, declaredParameterOids)`), so parameter typing is identical below and above
  the threshold and same-SQL-different-types re-prepares under a distinct key. The ADR's
  "keyed by SQL + parameter types and search_path" contract now holds.
- **Status note (analysis-012):** the shipped cache budget is an entry-count LRU
  (`preparedStatementCacheQueries`, default 256), not the byte-size "memory budget by
  SQL text + metadata size" described above -- a deliberate simplification, kept as a
  wording deviation. Two behavioral gaps in this ADR's contract are tracked in N1.17:
  the 0A000 transparent re-prepare retries inside an already-failed transaction and
  masks the original error with 25P02 (A12-M9), and an app-issued `DEALLOCATE ALL` is
  not detected by the cache, so the next execute fails with 26000 (A12-M10).

### ADR-0013: Pooler and proxy compatibility

- Real deployments include PgBouncer (transaction pooling), RDS-Proxy-style
  systems, and protocol-aware middleware. These break assumptions about
  server-side session state: named prepared statements, statement cache,
  `LISTEN/NOTIFY`, temp tables, advisory locks, `SET` state, server-side cursors,
  protocol-version negotiation, and cancellation keys.
- Provide a **pooler-compatible mode** (e.g. unnamed-only or simple-query mode,
  disable the named-statement cache, avoid session-state assumptions) and
  document which features are unavailable under transaction pooling. Where
  feasible, CI exercises a PgBouncer transaction-pooling job.

### ADR-0014: Batch execution via array-parameter rewrite (Accepted)

- A JDBC batch of a single parameterized INSERT runs today as N Bind/Execute/Sync
  round-trips -- the `N*L` latency wall pgjdbc's `reWriteBatchedInserts` addresses.
- Collapse a qualifying INSERT batch into **one** execution whose parameters are
  PostgreSQL arrays (`unnest`-style expansion), off by default and opt-in, gated on the
  server supporting multi-argument `unnest`. Non-qualifying batches fall back to the
  per-element path unchanged. Landed under N5.3; see `docs/adr/ADR-0014-batch-array-rewrite.md`.

### ADR-0015: JDBC URL scheme ownership and driver arbitration (Accepted)

- The native driver, the `org.postgresql`-shim compat driver, and the real pgjdbc can all
  answer `jdbc:postgresql://`; `DriverManager` then hands the connection to whichever
  registered first (classpath / `ServiceLoader` order), a silent-wrong-driver hazard.
- Resolved by a scheme-ownership and arbitration policy so the intended driver wins
  deterministically. **Implemented:** the native driver owns the canonical `jdbc:pg:` scheme
  (accepted unconditionally, parsed by the same grammar) and claims the legacy `jdbc:postgresql:`
  scheme only via per-connect `claimPostgresqlScheme` arbitration (`auto` default yields to a
  registered `org.postgresql.Driver`, with a one-shot WARN; `never`/`always` override); `PgDriver`
  gained `register()`/`deregister()`/`isRegistered()` and a `pgjava.jdbc.autoRegister=false`
  opt-out; and the compat shim fails fast when a duplicate `org.postgresql.Driver` is co-present.
  See `docs/adr/ADR-0015-jdbc-url-scheme.md`.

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
- **N4 Drop-in for pgjdbc:** wire the compat exception factory, fix the driver name,
  build the vendor-extension ring, resolve the layering deviation.
- **N5 Faster than pgjdbc:** benchmark harness, pipelining, batch rewrite, zero-copy
  framing, differential harness.
- **N6 Smarter and easier (the moat):** OpenTelemetry/Micrometer observability,
  resilience, type-safe row mapping, pipelining ergonomics.
- **N7 1.0 release:** reproducible signed Maven Central artifacts + complete docs.
- **N8 Advanced/optional (post-1.0):** replication, advanced JDBC, LOB streaming.

## First useful JDBC release (the MVP cut line)

The milestones above describe the full arc; this is the **ruthless minimum** for a
first artifact people can actually use. Everything not on this list is deferred
until after the driver is usable, even if its phase appears earlier in the
numbering.

In scope for the first release:

- connect over TLS + SCRAM (and trust/cleartext/MD5)
- simple + extended query protocols
- the pull result stream
- common scalar + temporal codecs (text/raw fallback, bool, int2/4/8, float4/8,
  numeric, text family, bytea, date/time/timestamp(tz), uuid; json/jsonb as text)
- transactions (autocommit + explicit)
- cancellation and timeouts
- prepared statements with prepareThreshold + cache
- JDBC `Driver`, `Connection`, `Statement`, `PreparedStatement`, the SQL rewrite
  layer, forward-only `ResultSet`, basic `DatabaseMetaData`, generated keys
- a simple `DataSource`
- batching (need not be pipelined at first)
- protocol 3.0 default (3.2 opt-in)

Explicitly deferred past the MVP: arrays, ranges/multiranges, composites,
user-defined-type cache, large objects, LISTEN/NOTIFY, replication, multi-host/
failover, COPY format helpers, pipelining, `CallableStatement`, `XADataSource`,
`ConnectionPoolDataSource`, scrollable/updatable result sets, and full
`DatabaseMetaData` catalog queries.

Status (analysis-012): every in-scope bullet above is implemented and verified end to
end except two verification gaps -- the simple `DataSource` has no functional test, and
`DatabaseMetaData` beyond the version methods has never run against a server. Both are
tracked in N1.18. The MVP is code-complete; what remains is verification.

---

## Current state and priority queue (2026-07-08, analysis-012)

Snapshot after the tenth-round comprehensive audit (`docs/analysis-012.md`: full
`mvn clean install` plus the `-Pintegration-tests` profile, both green, ~1,469 tests,
0 failures/errors/skipped, plus eleven deep-read audit passes). Where this section and
an older phase annotation disagree, this section is newer.

**Where we are:**

- Phases 0-24: code-complete through the MVP cut line and well beyond (COPY,
  LISTEN/NOTIFY, large objects, multi-host, XA, scrollable/updatable result sets,
  PgBouncer query modes). Open phase items: C0.9 (CI green run), C11.4 (general
  pipelining API; the batch half landed under N5.2), C17.3, C21.x, C23.15, the
  C23.16 residuals, and C24.1/C24.3/C24.5-C24.8.
- N1 (correct and trustworthy): done except the CI keystone (N1.6), A9-F4,
  A8-F11/A8-F12, and the new N1.17/N1.18 items from analysis-012.
- N2 (secure by default): done in code and unit tests; its "runs in CI" exit
  criterion rides on N1.6. N3 (feature-complete): done as scoped.
- N4 (pgjdbc drop-in): exception parity, driver name, layering, auth provider, and
  scope docs are done; the vendor ring (N4.3) and the pgjdbc-suite exclusion
  burn-down (N4.7, the real parity metric: 178 test classes currently never compile
  against the compat surface) are the remaining work.
- N5 (faster): pipelined batch, both batch rewrites, zero-copy framing, and the
  binary decoders all landed; the JMH micro-harness and quantification remain.
  Benchmarks (`scratch/benchmarks-20260708.txt`): native throughput is 99-128% of
  pgjdbc, read-side allocation already lower (69-75% bytes/op), write-side allocation
  ~2-2.8x pgjdbc with candidate sites identified under N5.7.
- N6 (observability/resilience), N7 (release), N8 (advanced): not started, by design.

**Priority queue (work top to bottom):**

1. **P0 -- restore automated trust.** N1.6/C0.9: push to a hosted remote and get one
   green CI run (unit + IT matrix + PgBouncer). Every other claim in this plan gains a
   safety net; until then "tested" means "tested when someone remembers to run it".
2. **P0 -- High-severity fixes (small, high blast radius).** N1.17 A12-H2 (the shared
   timer thread performs blocking cancel I/O), A12-H3 (JDBC `getObject` temporal
   mapping), A12-H4 (`IllegalArgumentException` escapes the JDBC boundary).
3. **P1 -- Medium correctness/security fixes.** N1.17 A12-M6..A12-M17 (auth-buffer
   zeroing, numeric NaN via getString, UTF-8 fail-loudly, 0A000-in-failed-txn,
   DEALLOCATE ALL detection, executeBatch busy-flag leak, cancel-disarm race, the
   JVM-global PSQLException factory, Calendar variants, scrollable maxRows,
   listener-thread shared state), plus N1.16 A9-F4 (setShort/setByte as int4) and the
   A12-LOW sweep.
4. **P1 -- verify what we ship.** N1.18: DatabaseMetaData catalog ITs,
   PgSimpleDataSource functional test, targetServerType selection tests, XA/pooled
   DataSource tests, the TLS negative matrix (expired cert, mTLS, CRL, SNI, min/max,
   custom context), 0A000/DEALLOCATE tests, unix-socket and trust-auth ITs.
5. **P2 -- pgjdbc drop-in (N4).** N4.7 exclusion burn-down as the tracked metric;
   N4.3 vendor-ring completion; A9-F6 compat metadata wording.
6. **P3 -- performance (N5).** N5.7 encode-side allocation (statement-held parameter
   arrays, write-through temporal encoders, per-execute churn, cached rewrite
   templates; details in analysis-010 and analysis-012 section 4d) -> N5.1 JMH
   micro-harness and a refreshed report -> N5.5 quantification -> N5.6 differential
   harness (wiring in compat-suites/pgjdbc).
7. **P3 -- pre-1.0 API lockdown (feeds N7).** Promote a real interface over
   `CoreConnection` (or bless the class and split it internally); unweld protocol
   types from the public surface (the ADR-0002/ADR-0006 AT RISK notes in
   analysis-012); add a debug-mode epoch check to the transient Row/ByteSlice
   contract; grow the wire corpus with real libpq/Wireshark captures.
8. **P4 -- N6 observability and resilience, then N7 release engineering, then N8.**

---

## Phase 0 -- Foundations and decisions

- [x] **C0.1** Scaffold parent + `pg-java-protocol` + `pg-java-core` modules with
  placeholder `package-info.java`. (no tests) [DONE]
- [x] **C0.2** Add this plan. (no tests) [DONE]
- [x] **C0.3** ADR-0001..0004 (I/O, module boundaries, testing, compatibility
  contract). (no tests)
- [x] **C0.4** ADR-0005..0008 (pull-first streaming, public API, exceptions,
  buffers). (no tests)
- [x] **C0.5** ADR-0009..0013 (TLS/security, secret boundary, type strategy,
  prepared/query-mode, pooler compatibility). (no tests)
- [x] **C0.6** Build hardening: `maven-enforcer-plugin` (require Java 21, ban
  convergent/duplicate deps), Surefire + Failsafe, integration-test profile. (no
  tests)
- [x] **C0.7** Dependency license gate: verify ongres SCRAM and slf4j-api are
  PostgreSQL-License-compatible (recorded in `docs/dependencies.md`). (no tests)
- [x] **C0.8** Code style: Spotless (palantir-java-format) + `.editorconfig`. (no
  tests) Note: the ASCII-only policy is now gated by `AsciiSourcePolicyTest` (N1.8,
  done); heavier static analysis (SpotBugs/Error Prone) remains tracked by N1.9.
- [ ] **C0.9** CI workflow: build + unit on push/PR; integration matrix (PG
  18/17/16/15/14 + a PgBouncer job). (no tests)
  Status: `.github/workflows/ci.yml` is written (unit + gates job, then a
  PG 14-18 Testcontainers matrix via `-Dpg.it.image`; the PgBouncer ITs ride the
  integration job) but has not yet run on a hosted runner -- the checkbox stays
  open until a green run validates it. Version-gated tests (direct TLS, PG17+)
  skip on older servers via JUnit assumptions.
- [x] **C0.10** Test-support: Testcontainers base class + reachability smoke
  test. (it)

## Phase 1 -- Protocol primitives (pg-java-protocol)

- [x] **C1.1** Buffer utilities: growable big-endian write buffer, read cursor,
  int/C-string/length-prefix helpers, byte slices; sizing per ADR-0008. (unit)
- [x] **C1.2** Protocol constants: version codes (3.0 = 196608, 3.2, SSL/GSS
  request codes), message type bytes, auth subtypes, transaction-status, format
  codes, well-known OID catalog. (unit)
- [x] **C1.3** Frame reader (incremental, sans-I/O): emit `(type, payload)`
  frames, partial/fragmented input, typeless startup-phase messages; check the
  length prefix against the optional max-message limit **before** reading the
  body (default: 1 GiB cap since N2.2; `UNLIMITED` opt-in). (unit)
- [x] **C1.4** Frame writer: typed messages and untyped startup-phase messages.
  (unit)

## Phase 2 -- Message model and codecs (pg-java-protocol)

- [x] **C2.1** Backend `ErrorResponse`/`NoticeResponse`, full field parsing. (unit)
- [x] **C2.2** Backend auth family decode: Ok, KerberosV5, Cleartext, MD5 (salt),
  SASL (mechanism list incl. recognizing unsupported ones), SASLContinue,
  SASLFinal, GSS/GSSContinue/SSPI (decoded only, for clean error reporting). (unit)
- [x] **C2.3** Backend `ParameterStatus`, `BackendKeyData` (**variable-length**
  secret, 4..256 bytes), `ReadyForQuery`. (unit)
- [x] **C2.4** Backend `RowDescription`, `NoData`, `ParameterDescription`. (unit)
- [x] **C2.5** Backend `DataRow`, `CommandComplete` (tag -> command + affected
  rows as **long** / insert OID), `EmptyQueryResponse`, `PortalSuspended`. (unit)
- [x] **C2.6** Backend `ParseComplete`, `BindComplete`, `CloseComplete`,
  `NotificationResponse`, `NegotiateProtocolVersion`. (unit)
- [x] **C2.7** Backend COPY messages and `FunctionCallResponse`. (unit)
- [x] **C2.8** Frontend startup-phase encoders: `StartupMessage`, `SSLRequest`,
  `CancelRequest`. The `CancelRequest` encoder is **protocol-version aware**:
  fixed 4-byte secret for 3.0, variable-length for 3.2; an opaque key from
  unknown middleware is emitted as raw bytes, never reinterpreted. (unit)
- [x] **C2.9** Frontend auth: `PasswordMessage`, `SASLInitialResponse`,
  `SASLResponse`. (unit)
- [x] **C2.10** Frontend simple query: `Query`. (unit)
- [x] **C2.11** Frontend extended: `Parse`, `Bind`, `Describe`, `Execute`,
  `Close`, `Sync`, `Flush`. (unit)
- [x] **C2.12** Frontend `CopyData`, `CopyDone`, `CopyFail`, `FunctionCall`,
  `Terminate`. (unit)
- [x] **C2.13** Golden round-trip tests against golden fixtures (ADR-0003). The
  fixtures are currently **spec-derived** (hand-built from the protocol message-format
  spec, encoder-independent), not yet captured from libpq/Wireshark; the capture-based
  ground-truth corpus remains aspirational (analysis-004). (unit)
- [x] **C2.14** Establish the **wire-compatibility corpus** as a named, structured
  test resource (not scattered one-offs): startup/auth, TLS negotiation, simple
  query, extended query, COPY, error, malformed-length, and both protocol 3.0 and
  3.2 fixtures (plus PgBouncer/proxy captures where feasible). Subsequent phases
  add to this corpus rather than inventing local fixtures. (unit)
  Status (analysis-004): the structured corpus exists (14 fixtures, manifest-driven)
  and covers startup/auth (3.0+3.2), SSL negotiation, simple query, error, and
  malformed-length, but **extended-query, COPY, and SASL fixture categories are not
  yet present** and there are no proxy captures.

## Phase 3 -- Sans-I/O codec facade (pg-java-protocol)

- [x] **C3.1** `ProtocolDecoder`: bytes -> typed backend messages, phase-aware.
  (unit)
- [x] **C3.2** `ProtocolEncoder`: typed frontend messages -> bytes. (unit)
- [x] **C3.3** Property/fuzz tests: malformed input never crashes or
  over-allocates. (unit)
- [x] **C3.4** `module-info.java` for `pg-java-protocol`; verify dependency-free.
  (unit)

## Phase 4 -- Core foundations, no I/O (pg-java-core)

- [x] **C4.1** Public native API skeleton (ADR-0006): connection/client type,
  config entry, `PgResultStream`/`Row`, result summary, as interfaces. (unit)
- [x] **C4.2** Exception and warning model (ADR-0007). (unit)
- [x] **C4.3** Event/listener SPI with no-op default (lifecycle, notices,
  notifications), wired from the start. (unit)
- [x] **C4.4** Capability/compatibility model (ADR-0004): capabilities from a
  server version + protocol-version policy. (unit)
- [x] **C4.5** Buffer/memory management (ADR-0008): reusable buffers, optional
  pre-read message/value limits (message cap defaults to 1 GiB since N2.2; value cap
  defaults to unlimited). (unit)
- [x] **C4.6** Secret-handling utilities (ADR-0010): clearable holders,
  redaction. (unit)

## Phase 5 -- Transport and configuration (pg-java-core)

- [x] **C5.1** Configuration model: hosts/ports, database, user, clearable
  password (`char[]`/supplier), runtime params, timeouts (connect/login/socket/
  query/cancel), SSL settings, application_name, options. Immutable + builder;
  secrets redacted in `toString`. (unit)
- [x] **C5.2** Connection string parsing: `postgresql://` URIs and key-value,
  multi-host host/port matching, IPv6 host parsing, `hostaddr`, `PG*` env vars,
  percent-decoding, precedence. Multi-host connect and `targetServerType`/
  load-balancing semantics are now implemented (Phase 20, C20.1). (unit)
- [x] **C5.3** `.pgpass`/passfile and `pg_service.conf` resolution. (unit)
- [x] **C5.4** `Transport` interface + in-memory `ScriptedTransport`. (unit)
- [x] **C5.5** Programmable mock PostgreSQL server (test-only, ADR-0003). (unit)
- [x] **C5.6** Blocking socket transport (`java.net.Socket`): connect timeout,
  TCP options, `ReentrantLock`-guarded I/O (no pinning). (it)
- [x] **C5.7** Unix-domain socket transport (Java 21 `UnixDomainSocketAddress` /
  `SocketChannel`); empty/absolute-path host means a local socket. (unit)
  Label corrected (analysis-012): the only test is `UnixSocketTransportTest` against a
  local AF_UNIX echo server (no Docker, no PostgreSQL); an IT against a real server over
  a unix socket is tracked in N1.18.
  Resolved (analysis-008, A8-F1): read/network timeouts are now applied on this transport --
  `UnixSocketTransport.setReadTimeout` toggles the channel to non-blocking and bounds the read
  with a `parkNanos` poll to a deadline (non-destructive, `SO_TIMEOUT`-style; no `Selector`, which
  would pin). See C14.2 and N1.15.

## Phase 6 -- Startup, trust auth, and the walking skeleton (pg-java-core)

Earliest end-to-end path, over plaintext, before TLS/SCRAM.

- [x] **C6.1** Startup orchestration: send `StartupMessage` at the configured
  protocol version (**default 3.0**; `latest`/`3.2` opt-in handle
  `NegotiateProtocolVersion` fallback, ADR-0004), dispatch auth requests,
  accumulate `ParameterStatus` + `BackendKeyData` (variable-length) until
  `ReadyForQuery`; FATAL `ErrorResponse` maps to auth/connection exceptions.
  Record the negotiated protocol version for later cancellation. Tested via
  `ScriptedTransport`/mock server. (unit)
- [x] **C6.2** Trust / `AuthenticationOk` end-to-end over the blocking transport.
  (unit)
  Label corrected (analysis-012): no IT provisions trust auth (every IT authenticates
  with password/SCRAM); the trust path is covered by the mock-server
  `StartupOrchestratorTest`, and every successful IT traverses `AuthenticationOk`, so
  the real risk is low. A trust-auth IT is tracked in N1.18.
- [x] **C6.3** Minimal pull-cursor simple-query executor: send `Query`, drive a
  `PgResultStream` over the message stream to `ReadyForQuery`, exposing text/raw
  column values; multi-statement; clean close/drain. **Milestone M1: SELECT 1
  works.** (unit + it)

## Phase 7 -- TLS / transport security (pg-java-core)

- [x] **C7.1** `SSLRequest` negotiation + socket upgrade via `SSLContext`; fail
  closed on rejection when required; prefer/allow reconnect dance. (it)
- [x] **C7.2** `sslmode` spectrum + `ssl=true` = verify cert+hostname (ADR-0009);
  negative cases as tests (hostname mismatch, expired/untrusted cert). (it)
  Coverage gap (analysis-012): the promised expired-certificate negative test does not
  exist -- `TlsIT` covers untrusted-CA and hostname-mismatch only. Tracked in N1.18.
- [x] **C7.3** Trust material: system store vs CA file, mutual TLS, CRL, SNI, TLS
  min/max version, custom `SSLContext`/`SSLSocketFactory`. (unit + it)
  Coverage gap (analysis-004): the code is complete, but mutual TLS, CRL, SNI
  toggling, TLS min/max pinning, and the custom-context hook currently have **no
  automated tests of either kind** -- only CA-file trust and hostname verification are
  exercised. Tests pending; tracked in N1.18 (still true at analysis-012).
- [x] **C7.4** Direct TLS (`sslnegotiation=direct`, PG17+), gated to require+.
  (it)
- [x] **C7.5** Capture `tls-server-end-point` channel-binding data. (unit + it)

## Phase 8 -- Authentication completion (pg-java-core)

- [x] **C8.1** Cleartext password auth; password as `char[]`, zeroed after the
  `PasswordMessage`. (unit + it)
- [x] **C8.2** MD5 password auth (known vectors); clear intermediates; honor
  `require_auth` refusal of MD5. (unit + it)
- [x] **C8.3** SASL `SCRAM-SHA-256` via ongres; clear password/intermediates.
  (it)
- [x] **C8.4** `SCRAM-SHA-256-PLUS` channel binding; `channelBinding`
  disable/prefer/require policy with downgrade protection. (it)
- [x] **C8.5** `require_auth` policy enforcement and a clear "unsupported
  authentication mechanism" error for out-of-scope mechanisms (GSS/SSPI/OAuth).
  (unit + it)
- [x] **C8.6** Post-auth bootstrap: capabilities from `server_version`, force
  UTF8/ISO defaults (ADR-0011), charset, integer_datetimes, TimeZone. (unit + it)

## Phase 9 -- Pull-stream result API and simple-query completion (pg-java-core)

- [x] **C9.1** Finalize `PgResultStream`/`Row` semantics: current-row lifetime,
  connection-busy rules, early termination, close/drain. (unit + it)
- [x] **C9.2** Make async-message handling central to the executor:
  `NoticeResponse`/`ParameterStatus`/`NotificationResponse` accepted at any valid
  point; route via the event SPI; **apply** runtime `ParameterStatus` changes
  (client_encoding/TimeZone/DateStyle/standard_conforming_strings) to live state.
  (unit + it)
- [x] **C9.3** Error handling and aborted-transaction state; drain to
  `ReadyForQuery`; mark broken vs reusable. (unit + it)
- [x] **C9.4** Adapters on the cursor: `forEach`/`RowConsumer`, `map`, `collect`,
  exactly-one/at-most-one, count. (unit + it)
- [x] **C9.5** API-review checkpoint (ADR-0006). (no tests)

## Phase 10 -- Type system and value codecs (pg-java-core)

Strategy per ADR-0011; tested through the Phase 6/9 executor. Sliced so a usable
driver exists after the first few items; later slices are post-MVP.

- [x] **C10.1** Codec SPI + registry; built-in OIDs global, user OIDs
  per-connection/per-database; format negotiation; conservative binary policy.
  (unit)
- [x] **C10.2** Text/raw fallback codec + `Row` typed-getter integration: every
  type is at least accessible as text/bytes, so the driver is usable before any
  specific codec exists. [MVP] (unit + it)
- [x] **C10.3** Unknown-parameter/null typing and `setString` policy (varchar vs
  unspecified). [MVP] (unit + it)
- [x] **C10.4** Core JDBC primitive codecs: bool, int2/4/8, float4/8 (NaN/Inf),
  numeric (BigDecimal; NaN, Inf on PG14+), text family, bytea; typmod handling.
  [MVP] (unit + it)
- [x] **C10.5** Temporal codecs (binary-preferred): date/time/timetz/timestamp/
  timestamptz/interval; +/-infinity; BC/large years. [MVP] (unit + it)
- [x] **C10.6** uuid, json/jsonb (as text by default), inet/cidr/macaddr/
  macaddr8. [MVP] (unit + it)
- [x] **C10.7** Remaining scalars: xml, money, bit/varbit. (post-MVP) (unit + it)
- [x] **C10.8** Arrays (incl. enum/composite/domain arrays, null elements, lower
  bounds, multi-dim). (post-MVP) (epic) (unit + it)
  Correction (analysis-007, F3 -- RESOLVED): built-in arrays always decoded, but
  user-defined element arrays did not -- `TypeCache.queryAndRegister` handled typtype e/d/c
  only, so `enum[]`/`composite[]`/`domain[]` returned the raw literal as text. Fixed in
  N1.13/A7-F3: `queryAndRegister` detects typcategory 'A', resolves the element codec, and
  registers an array codec over it (`UserTypeCodecs.arrayCodec`), so the claim now holds.
  (unit: `UserTypeCodecsTest`; it: `UserDefinedTypesIT`)
- [x] **C10.9** Per-database type cache (enums/domains/composites) with
  invalidation on DDL/`search_path` change. (post-MVP) (epic) (unit + it)
  Correction (analysis-007, F4 -- RESOLVED): the cache resolves enums/domains/composites and
  now honors "with invalidation" for what a connection can see -- a same-connection DROP/ALTER
  of a TYPE or DOMAIN and any DISCARD clear the cache (via
  `SessionCommands.invalidatesTypeCache`), plus `reset()` and an explicit
  `CoreConnection.invalidateTypes()`. Cross-connection same-OID alters are re-resolved only on
  reset/invalidateTypes (documented). Fixed in N1.13/A7-F4. (unit: `SessionCommandsTest`; it:
  `UserDefinedTypesIT`)
- [x] **C10.10** Range and multirange (gated PG14+). (post-MVP) (unit + it)
- [x] **C10.11** User-codec extension point for application-supplied types.
  (post-MVP) (unit + it)

## Phase 11 -- Extended query protocol (pg-java-core)

- [x] **C11.1** Parameterized query via unnamed statement/portal fast path;
  parameter encoding/typing; reuse the pull cursor; query-mode knob (ADR-0012).
  (unit + it)
- [x] **C11.2** Portals + fetch size: bounded `Execute` + `PortalSuspended`
  resumption, under the same cursor. (unit + it)
- [x] **C11.3** Result format policy (binary vs text per type/column). (unit + it)
- [ ] **C11.4** Pipelining / batched extended messages with error-boundary
  semantics. (epic) (unit + it)
  Status (analysis-012): roughly half implemented -- the windowed pipelined batch path
  with error-boundary semantics landed under N5.2 (`CoreConnection.executeBatch`); the
  open remainder is the general user-facing pipelining API (queueing arbitrary
  statements outside a batch), with its ergonomics under N6.4.
- [x] **C11.5** API-review checkpoint (ADR-0006). (no tests)

## Phase 12 -- Prepared statements and cache (pg-java-core)

- [x] **C12.1** Prepared statement objects (named); Describe for param/result
  metadata; reuse. (unit + it)
- [x] **C12.2** prepareThreshold + cache (search_path-sensitive key, memory
  budget, disable mode, unnamed path); transparent re-prepare on 0A000. (epic)
  (unit + it)
  Correction (analysis-004, F6 resolved): the search_path key component was inert (the
  server does not report `search_path` via `ParameterStatus`, and `setSearchPath` never
  updated the map). Fixed: `setSearchPath` now records the value (re-keying the cache so
  alternating schemas keep both plan families), and `SessionCommands` conservatively
  invalidates + deallocates the cache before a top-level SET/RESET touching search_path,
  RESET ALL, or any DISCARD (a user-issued `DISCARD ALL` previously broke cached
  statements with 26000). Server-side changes the client cannot see (function SET
  clauses, set_config in queries) are backstopped by the server's own plan revalidation
  (PostgreSQL 9.3+). (unit: `SessionCommandsTest`, `StatementCacheSearchPathTest`
  observing Parse/Close frames; it: `StatementCachingIT` schema-swap + DISCARD cases)
  Still true: the "memory budget" is an **entry-count LRU cap, not a byte budget**, and
  the 0A000 retry inside an explicit (now-FAILED) transaction fails with 25P02 -- see
  docs/follow-up.md.
  Correction (analysis-007, F1/F2 -- RESOLVED): promotion to a named statement previously
  dropped the declared parameter-type OIDs (`prepare()` sent `new int[0]` while the unnamed
  path declared codec-derived OIDs), and the cache key omitted parameter types, so query
  semantics changed at `prepareThreshold` (live-reproduced: bigint `$1 + 1` failed `out of
  range for type integer` on promotion; result types flipped int8->int4). Fixed in
  N1.13/A7-F1+A7-F2: `executeCached` encodes once and carries the declared OID vector into
  both `cacheKey(...)` and the promoted `prepare(sql, declaredParameterOids)`, so typing is
  identical across the threshold and differing type profiles re-prepare under distinct keys.
  (unit: `StatementCacheParameterTypeTest`)

## Phase 13 -- Transactions and session state (pg-java-core)

- [x] **C13.1** Transaction control: autocommit semantics (when to send `BEGIN`),
  implicit transactions in multi-statement simple queries, commit/rollback,
  status from `ReadyForQuery`. (unit + it)
- [x] **C13.2** Failed-transaction state: reject most commands until rollback;
  optional savepoint-based autosave/retry mode (for cached-plan failures). (unit
  + it)
- [x] **C13.3** Savepoints; isolation level and read-only timing
  (`BEGIN ...` vs `SET SESSION CHARACTERISTICS`); search_path/application_name.
  (unit + it)

## Phase 14 -- Cancellation and timeouts (pg-java-core)

- [x] **C14.1** Out-of-band cancellation, **keyed to the negotiated protocol**:
  3.0 sends a fixed 4-byte secret, 3.2 sends the variable-length secret, and an
  opaque middleware key is sent as preserved raw bytes (never reinterpreted). A
  side connection sends `CancelRequest` and gets no reply; the driver continues
  reading the original connection to learn the outcome (which remains
  authoritative even if the cancel connection fails), and handles the race where
  the cancel arrives after the query already completed. Cancel connect/socket
  timeouts. (it)
  Resolved (analysis-007, F5): the cancel side connection now negotiates TLS whenever the
  connection being cancelled is encrypted (`CoreConnection.cancel()` passes `channel.isTls()`;
  `Cancellation` runs the same `SslNegotiation`/`TlsNegotiator` path as connect), so cancels
  reach the backend in TLS-only deployments (TLS-terminating proxies, managed PG, stunnel).
  A Unix-socket cancel stays plaintext. Fixed in N1.13/A7-F5.
- [x] **C14.2** Client query/statement timeout (distinct from server
  `statement_timeout`); socket read timeouts; clean post-cancel recovery. (unit +
  it)
  Resolved (analysis-008, A8-F1): socket read timeouts are now applied on all three transports.
  TCP/TLS use `SO_TIMEOUT`; `UnixSocketTransport` (which has no `SO_TIMEOUT`) bounds the read with
  a non-blocking `parkNanos` poll to a deadline -- non-destructive, so `setNetworkTimeout` /
  bounded `isValid(timeout)` and the NOTIFY listener poll tick behave uniformly. See N1.15.

## Phase 15 -- Resource lifecycle (pg-java-core)

- [x] **C15.1** Close semantics: `close()` while a query/result stream is active;
  socket EOF mid-message; mark connection broken vs reusable. (unit + it)
- [x] **C15.2** Cleanup after failed auth/startup and after a protocol violation;
  leak detection policy; warning chain. (unit + it)
- [x] **C15.3** Connection reset/validate for external pools: `RESET ALL`,
  `DISCARD ALL` (rollback first; clears the prepared-statement cache), `SELECT 1`
  liveness, graceful `Terminate`. No built-in pool. (unit + it)

## Phase 16 -- Pooler and proxy compatibility (pg-java-core)

- [x] **C16.1** Pooler-compatible mode (ADR-0013): unnamed-only/simple-query
  modes, disable named-statement cache, document unavailable features under
  transaction pooling; PgBouncer tests where feasible. (epic) (it)

## Phase 17 -- COPY (pg-java-core)

- [x] **C17.1** COPY OUT stream (respect value-size limits). (unit + it)
- [x] **C17.2** COPY IN stream (`CopyDone`/`CopyFail`). (unit + it)
- [ ] **C17.3** COPY format helpers (text/CSV/binary). Deferrable. (unit + it)

## Phase 18 -- LISTEN / NOTIFY (pg-java-core)

- [x] **C18.1** Notification ownership design: polling delivery as baseline;
  background delivery only on a connection the app dedicates to listening, via a
  virtual-thread reader, with the single-threaded-per-use conflict spelled out;
  deliver via the event SPI. (epic) (unit + it)
  F10 resolved (analysis-004): a volatile `listening` state now rejects queries at
  `requireIdle()` (and the deallocate/isValid/pollNotifications direct checks) with a
  clear error while the listener owns the socket; non-async messages during listening
  mark the connection broken (protocol desync) instead of being silently discarded; and
  `stopListening()` joins the reader via a resumable poll-tick read timeout and returns
  the connection to query duty -- which also stops a configured socketTimeout from
  killing an idle listener. (unit: `NotificationListenerTest` over the loopback server
  -- reject-while-listening + async delivery, stop-and-reuse, desync-marks-broken; it:
  `NotificationsIT.backgroundListenerDeliversNotification` push-delivery end-to-end)

## Phase 19 -- Large objects (pg-java-core, deferrable)

- [x] **C19.1** `lo_*` fastpath API. (unit + it)
  Coverage update (analysis-006): the analysis-004 "no automated tests" note is now
  **stale** -- `LargeObjectsIT` (core, 64-bit seek/tell round trips) and
  `LargeObjectManagerIT` (pgjdbc-compat) exercise the API against a real server.

## Phase 20 -- Multi-host and failover (pg-java-core)

- [x] **C20.1** Multi-host connect, `targetServerType` (primary/secondary/any),
  load balancing, failover on connect. (it)
  Coverage gap (analysis-004): connect-failover is covered by a unit test over a
  loopback server, but `targetServerType` selection and load balancing have **no
  integration test** despite the `(it)` tag. F7 (out-of-band cancel / query-timeout
  targeted `config.firstHost()`, not the host actually connected) is fixed:
  `CoreConnection` records `connectedHost` and `Cancellation` uses it
  (`CancellationTest` proves the request reaches the connected host with an unroutable
  first host; the failover unit test pins `connectedHost()`). A true multi-host cancel
  IT needs two live servers and stays infeasible locally.

## Phase 21 -- Replication (pg-java-core, advanced/optional)

- [ ] **C21.1** Physical replication (`START_REPLICATION`, CopyBoth, keepalives).
  (it)
- [ ] **C21.2** Logical replication / decoding stream. (it)

## Phase 22 -- Observability, resilience, core modularization (pg-java-core)

- [x] **C22.1** SLF4J-API logging; secrets never logged; URLs redacted. (unit)
  Accuracy note (analysis-004): logging is currently only ~3 debug lines (connect
  success/failure and mark-broken), **not "across connect/auth/query/error"** as the
  item originally read. The secret-redaction half is real and unit-tested; broader
  log-site coverage is still to do.
- [ ] **C22.2** Tracing/metrics adapters over the event SPI (optional side
  modules). (unit)
- [ ] **C22.3** Failure-injection/resilience tests; protocol-violation and
  resource-exhaustion hardening. (unit + it)
- [x] **C22.4** `module-info.java` for `pg-java-core`. (unit)

## Phase 23 -- JDBC layer (pg-java-jdbc)

Lean first, breadth later. M5 = the walking skeleton (through C23.8); M6 adds
production features; advanced items are explicitly later.

- [x] **C23.1** Create the module; register in parent; depend on core. (no tests)
- [x] **C23.2** **SQL rewrite/parse layer** (before PreparedStatement): a real
  lexer handling single-quoted/escaped strings, double-quoted identifiers, line/
  block comments, dollar-quoted strings, `?` -> `$n` (skipping `?` in literals/
  comments/operators), casts like `?::uuid`, and JDBC escape syntax
  (`{fn ...}`, `{call ...}`, date/time literals, outer joins). (epic) (unit)
  F18 (half 1) resolved (analysis-004): the lexer assumes standard string literals, so
  `SessionBootstrap` now refuses `standard_conforming_strings=off` at connect time (under the
  default `forceSessionDefaults`) rather than silently mis-lexing a backslash-escaped quote and
  desyncing placeholder numbering; `forceSessionDefaults(false)` opts out per ADR-0011. (unit:
  `PgConnectionsTest.refusesStandardConformingStringsOff`)
- [x] **C23.3** `java.sql.Driver` + auto-registration, `acceptsURL`,
  `getPropertyInfo`, URL/property -> core config (secret boundary, ADR-0010).
  (unit + it)
- [x] **C23.4** `Connection`: autocommit, isolation, read-only, close, isValid,
  warnings, unwrap. (unit + it)
  F17 resolved (analysis-004): `isValid(int)` now honors its timeout by routing through
  `core.isValid(Duration.ofSeconds(timeout))` (bounded socket read, `timeout == 0` ->
  unbounded per the JDBC contract, negative -> `SQLException`), so a hung server can no
  longer make `isValid` block indefinitely. (it: `DriverConnectIT`)
- [x] **C23.5** Simple `DataSource` (returns plain connections; no pool): JDBC
  users expect a `DataSource` early, often before advanced metadata.
  `ConnectionPoolDataSource`/`XADataSource` stay later (C23.16). [MVP] (unit + it)
  Coverage gap (analysis-004): `PgSimpleDataSource` exists but **no test ever obtains a
  connection from it** (only the connection-free conformance matrix references it). A
  functional test is pending. Still true at analysis-012 -- the only MVP bullet with no
  end-to-end proof; tracked in N1.18.
- [x] **C23.6** `Statement`: execute/Query/Update/LargeUpdate, update counts, fetch
  size, max rows, escape processing. (unit + it)
  Correction (analysis-004): **multiple result sets are NOT implemented** --
  `getMoreResults` hardcodes `return false` and only the first result of a
  multi-statement execution is exposed. Multiple result sets are deferred to N3.4 (see
  `docs/follow-up.md`); the earlier "multiple results" wording here was inaccurate.
- [x] **C23.7** Forward-only `ResultSet` + `ResultSetMetaData`: getXxx, wasNull,
  conversions, single-value streams (`getBinaryStream`/`getCharacterStream`).
  (unit + it)
- [x] **C23.8** `PreparedStatement` (uses C23.2) + `ParameterMetaData`. **M5.**
  (unit + it)
- [x] **C23.9** JDBC <-> core type mapping (`getObject`/`setObject`,
  `java.sql.Types`, java.time + legacy date/time, calendars). (unit + it)
- [x] **C23.10** `SQLException` mapping from `PgException` SQLSTATE classes;
  warnings. (unit + it)
  F15 resolved (analysis-004): server DETAIL/HINT are now folded into the `SQLException`
  message (pgjdbc-style) instead of being attached as synthetic `setNextException` entries
  that corrupted the standard `getNextException` batch idiom; the full structured fields
  (detail/hint plus position/schema/table/column/constraint) stay retrievable via
  `getCause().serverMessage()`. `PgConnection.setTransactionIsolation`/`setReadOnly` now
  wrap core calls in the shared `RuntimeException -> PgSqlExceptions.wrap` pattern so no
  unchecked `PgException` leaks from a `java.sql.Connection` method. (unit:
  `PgSqlExceptionsTest`)
- [x] **C23.11** Generated keys (`RETURNING`), holdability, JDBC savepoints. (unit
  + it)
  F16 resolved (analysis-004): the generated-keys `RETURNING` rewrite now detects the
  leading command and an existing `RETURNING` via the SQL lexer (`SqlParser.firstKeyword`/
  `containsKeyword`, reusing the parser's literal/quote/dollar-quote/comment skipping)
  rather than raw-string regex + `startsWith`, so a `returning` inside a literal, a leading
  block comment, or a DML keyword hidden in a comment no longer mis-triggers the append.
  Follow-up RESOLVED (N1.12 F2, verified analysis-012): `SqlParser.endOfFirstStatement`
  is the lexer-based end-of-first-statement locator and `PgStatement` appends `RETURNING`
  there. (unit: `PgGeneratedKeysRewriteTest`, `SqlParserEndOfStatementTest`)
- [x] **C23.12** `DatabaseMetaData` basics (identifiers, capabilities, type
  info). (unit + it)
  Coverage gap (analysis-012): the basics are unit-tested and every IT fetches the
  server version, but the seven hand-written catalog queries added later under N3.3
  (getTables/getColumns/getPrimaryKeys/getImported-/getExportedKeys/getProcedures/
  getFunctions/getUDTs) have no test against a real server, and the
  `PgDatabaseMetaDataTest` javadoc incorrectly claims the ITs exercise them. Tracked
  in N1.18.
- [x] **C23.13** Batch execution (non-pipelined acceptable initially; pipelined
  once C11.4 lands). (unit + it)
  Coverage update (analysis-006): the analysis-004 "no automated tests" note is now
  **stale** -- `JdbcBatchIT` covers ordinary batch counts, failure clearing, and
  generated keys. Update (analysis-012): the "still open" array-rewrite failure path has
  since been fixed under N1.12 F1 (`executeArrayBatch` clears `parameterBatch` in a
  `finally`) and batch pipelining landed under N5.2 -- nothing remains open on this item.
- [x] **C23.14** `module-info.java` (requires `java.sql`). (unit)
- [ ] **C23.15** JDBC compliance / conformance suite **with a triage matrix**
  classifying every feature as: fully supported / supported-with-limitation /
  deliberately unsupported / deferred / not-applicable-to-PostgreSQL. Cover at
  least `CallableStatement`, scrollable/updatable result sets, `Blob`/`Clob`/
  `SQLXML`/`Array`, holdability, generated keys, and escape processing. (it)
- [ ] **C23.16** Advanced (deferred): `CallableStatement`, full
  `DatabaseMetaData` catalog queries, scrollable/updatable result sets,
  `XADataSource`, `ConnectionPoolDataSource`, `Array`/`Blob`/`Clob`/`SQLXML`/
  `Struct`. (epic) (unit + it) **Largely implemented:** `PgCallableStatement`
  (function form; name-bound setters throw), `PgXADataSource`/`PgXAConnection`/
  `PgXAResource` (real 2PC over `PREPARE TRANSACTION`), `PgConnectionPoolDataSource`/
  `PgPooledConnection`, scroll-insensitive/updatable `PgResultSet`
  (`MaterializedResultStream` + `UpdatableResultSetSupport`), and read-side
  `Array`/`Blob`/`Clob`/`SQLXML`/`Struct`. **Remaining** (corrected by analysis-012:
  the `setArray`/`createArrayOf` write side has since landed, with `PgArrayTest`):
  `CALL`-procedure + INOUT semantics (N3.4), the residual shaped-empty catalog methods
  (N3.3/A9-F5), large-object-backed `Blob`/`Clob` for pgjdbc parity (N4.7), and the
  conformance/triage matrix (C23.15).

## Phase 24 -- Quality, packaging, release

- [ ] **C24.1** JMH benchmarks with **explicit target comparisons vs pgjdbc**
  (so they are not vanity numbers): connect latency, simple-query latency,
  extended-query latency, repeated prepared-statement execution, fetch-size
  behavior, decode throughput for common types, memory use for large result
  sets, and COPY throughput. (no tests)
- [x] **C24.2** Virtual-thread pinning test under load. (it) Landed as
  `VirtualThreadPinningIT` under N1.7 (JFR-based, asserts zero pins in
  `com.jackdb.pgjava.core.transport`); hosted-CI verification rides with N1.6.
- [ ] **C24.3** Differential test harness vs libpq/pgjdbc. (it)
- [x] **C24.4** Coverage gates (JaCoCo). (no tests) Landed under N1.9 (per-module
  `BUNDLE` check at verify, 0.20 line/branch floor); the static-analysis half
  (ErrorProne/SpotBugs/etc.) stays deferred to docs/follow-up.md.
- [ ] **C24.5** Expanded fuzzing. (unit)
- [ ] **C24.6** Javadoc, user guide, docs site. (no tests)
- [ ] **C24.7** PostgreSQL version matrix + PgBouncer job in CI. (it)
- [ ] **C24.8** Release engineering: semver, changelog, signing, Maven Central,
  reproducible builds. (no tests)

---

## Post-MVP milestones (N1-N8): path to best-in-class

Phases 0-24 build a usable, hardened driver. This section sequences the work that
makes pg-java the **best** PostgreSQL driver on the JVM, not merely a clean one. It
distills `docs/analysis.md` (severity-tagged findings H1-H4, M1-M9) and the
second-round review `docs/analysis-002.md`, the still-open C-items above, and the
gap-to-pgjdbc analysis into eight ordered milestones. (Second-round Tier-0 items
already resolved: the literal NUL byte in `CoreConnection.java` is escaped, the
C0.6-C0.8 build hardening is in place, and multi-host connect is implemented.) The
third-round review `docs/analysis-003.md` (deep on security and performance) is folded
in below: its correctness finding C1 (range/array parameter codec collision) was
already resolved by the N3.1 work, and its High security regression (N2.8, the SCRAM
secret-zeroing leak) is now fixed. What remains open from it is reflective-loader
hardening (N2.9, the next security item) and a batch of hot-path performance wins (N5.7).
The fourth-round review `docs/analysis-006.md` is folded into **N1.12** (findings
F1-F12): it flipped several stale plan notes (C19.1/C23.13 tests now exist, N5.3 array
rewrite landed, N5.7 P2/P5 landed, C24.2/C24.4 landed) and surfaced two High JDBC
correctness bugs (F1 array-batch clearing, F2 RETURNING-in-comment) plus a cluster of
Medium contract defects (F3-F7) and cross-references to open milestones (F8->N4.4,
F9->ADR-0012, F10->N3.4, F11->N4.3, F12->N3.3).
The fifth-round due-diligence audit `docs/analysis-007.md` (full read + a live exercise
against PostgreSQL 16.14) is folded into **N1.13** (its own findings F1-F11): it confirmed
the plan's checkbox honesty but **escalated the prepared-statement type-OID defect from
PLAUSIBLE to a live-reproduced High** (its F1, ESCALATES N1.12 F9) and surfaced new
untracked items -- user-type array decode (F3), type-cache DDL invalidation (F4),
plaintext-only cancel (F5), never-shrinking buffers (F7), a flaky login-timeout test with
a possible interrupt-leak race (F8), and a date text-fallback truncation (F9) -- plus a
doc-drift cluster (F10: ADR-0004 version floor, conformance-matrix rows, ADR index).
The sixth-round audit `docs/analysis-008.md` (a static read plus a build-environment review;
Maven was unavailable in that sandbox, so its build status is "not locally verified") is folded
into **N1.15**, with its F1-F12 prefixed `A8-F*`. Most of its findings were already tracked; the
genuinely new, actionable ones are the Unix-socket read-timeout gap (A8-F1), an
unterminated-quote parser bug (A8-F6), and a `BackendKeyData` secret-length hardening (A8-F4).
The seventh-round audit `docs/analysis-009.md` (static-only; Maven again absent) is folded into
**N1.16**, prefixed `A9-F*`. It confirmed four new batch/type correctness holes -- two of them
High and inside the N5.2 batch-pipelining primitive: the pipelined `executeBatch` silently
discards returned rows (A9-F1) and parses using only the first element's parameter types (A9-F2),
plus an up-front whole-batch encode (A9-F3) and `setShort`/`setByte` binding as int4 (A9-F4) --
alongside doc-drift (N3.3 over-claim, compat "drop-in" metadata).
The eighth round, `docs/analysis-010.md`, is the hot-path allocation-reduction task list
executed in waves under **N5.7** (its own file tracks per-task status). The ninth round,
`docs/analysis-011.md` (code-level triage of an external due-diligence report), scheduled
six fixes that have ALL landed: F1 incremental batch encode (closes A9-F3, commit cac907c),
F2 the deferred-deallocation queue (closes N1.14, commit daccd44), F3 best-effort close of
a failed batch run's named statement (39f7c83), F4 `reset()` dropping the stale tracked
search_path (1522fb6), F8 compat `cancelQuery` (8ce9b87), and F11 a doc correction
(ffeb3ab).
The tenth-round comprehensive audit `docs/analysis-012.md` (full build + integration run,
both green, plus eleven deep-read passes) is folded into **N1.17** and **N1.18** below,
prefixed `A12-*`: zero Critical findings, four High (one of them the still-open CI
keystone, N1.6), a Medium correctness/security cluster, and a set of shipped-but-untested
surfaces. It also drives the "Current state and priority queue" section above.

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
flash. A driver with known correctness bugs and no CI cannot credibly be "the best,"
regardless of feature count. N1 and N2 come first and may run in parallel.

### N1 -- Correct and trustworthy

Convert every claim into something fixed or verified by automation. Highest-leverage
milestone in the plan.

- [x] **N1.1** Resolve H1 (pull stream auto-close on full drain): release the
  connection on the terminal row, or correct ADR-0005 + the Javadoc to require explicit
  `close()`. Make code and docs agree. (sharpest gap)
- [x] **N1.2** Resolve H2: JDBC `setQueryTimeout`/`setNetworkTimeout`/`maxFieldSize` are now
  enforced, not silently ignored. `maxFieldSize` truncates String/byte[] result values
  (`PgResultSet`, unit-tested); `setNetworkTimeout` applies to the socket via the new
  `Transport.setReadTimeout` (`NetworkTimeoutIT`); and `setQueryTimeout` threads a per-execute
  override into core's out-of-band cancel (applied at the JDBC execute sites), verified by
  `QueryTimeoutIT` (a streamed query is cancelled with SQLSTATE 57014).
  F8 resolved (analysis-004): the arm-after-prime limitation is gone. The timer is now
  armed BEFORE the request is sent (`armQueryTimeout`, per attempt) and the disarm action
  is the stream constructor's close hook, so every exit path disarms -- including results
  that complete or fail during priming, the F1 trailing-error rethrow, and send/prime
  failures (execute-site catch; double-disarm is a no-op). A bare `SELECT pg_sleep(30)`
  is now cancelled by the client timeout on both protocol paths
  (`CancellationTimeoutIT`, `QueryTimeoutIT`); arming order and every disarm path are
  unit-tested via the `activeQueryTimeout` seam (`CoreConnectionExecuteTest`). The F7
  half is also fixed: the cancel this rides on targets the connected host.
- [x] **N1.3** Resolve M3: mark the connection broken (and close the socket) on
  write/flush failure so `isBroken()` is trustworthy for external pools.
- [x] **N1.4** Resolve M4 (`QueryMode.SIMPLE` honored for params), M5 (`SimpleRow
  .getString` uses session `client_encoding`), M6 (prune `useCounts` on eviction).
- [x] **N1.5** Low cluster: `CoreConnection` now implements `PgConnection` and `execute`
  is widened to `List<?>` (so `List<String>` is accepted), with `isValid(Duration)` bounding
  the liveness check via the socket read timeout; the `SocketTransport.close()` doc was
  already fixed. The `CommandComplete` tag memoization (minor per-query perf) is tracked
  under N5.7 (P11).
- [ ] **N1.6** Stand up CI (C0.9 + C24.7): unit on push/PR; integration matrix across
  `pg.it.image` = postgres 14/15/16/17/18 + the PgBouncer transaction-pooling job.
  Current state (analysis-004): the full suite, including the Testcontainers
  integration tests under `-Pintegration-tests`, is run **locally** and is green; there
  is no hosted CI yet (intentional for now). This item covers automating that run so
  regressions are caught without a manual local pass.
  Progress: the workflow file (`.github/workflows/ci.yml`) is written with the
  unit-and-gates job plus the PG 14-18 matrix, and `DirectTlsIT`'s PG17+-only positive
  paths now skip on older servers (the one version-gated suite), verified locally
  against `postgres:14`. Remaining: push, watch a hosted run go green, then check the
  boxes. The eventual goal extends the matrix far below 14 (toward 8.4), which will
  need non-official server images and per-feature gating as those servers lack
  SCRAM/protocol features.
- [x] **N1.7** Added the virtual-thread non-pinning load test (C24.2):
  `VirtualThreadPinningIT` runs 50 virtual threads (each its own connection, under the
  server's default `max_connections`), each fully draining `generate_series(1, 5000)` three
  times over the plaintext `SocketTransport`, while a JFR recording captures
  `jdk.VirtualThreadPinned` events at a zero threshold. It asserts zero pins whose stack trace
  enters `com.jackdb.pgjava.core.transport`, proving the driver's `ReentrantLock`-guarded I/O
  never pins a carrier (ADR-0001). Preferred JFR events over the deprecated-for-removal
  `-Djdk.tracePinnedThreads`. Build wires `jdk.jfr` into test-compile and the failsafe fork
  (`--add-modules`/`--add-reads`). TLS is deliberately excluded (JDK `SSLSocket` internals can
  pin on Java 21, outside the driver). (it)
- [x] **N1.8** Made the ASCII-only policy a real gate: `AsciiSourcePolicyTest` walks the
  reactor and byte-scans every file under each module's `src/` tree, failing the build (in the
  normal `test` phase) on any byte `>= 0x80` or any control character other than tab/LF/CR --
  covering both non-ASCII (smart quotes, em-dashes) and the analysis-002 NUL/control-byte
  incident, reported as `file:line:col`. Fixed the five pre-existing em-dashes in Javadoc that
  it flagged, and replaced the pom's fictional "gated in CI" comment with a pointer to the test.
  A scanned-count guard prevents a silent no-op if root resolution ever breaks. (unit)
- [x] **N1.9** Coverage gate landed (C24.4): a JaCoCo per-module `BUNDLE` `check` runs at
  verify with a 0.20 line/branch floor -- a regression tripwire set safely below the weakest
  module (pg-java-jdbc unit ~27% line/~30% branch), disabled explicitly in the classless
  `pg-java-coverage` aggregator. The static-analysis half (ErrorProne + NullAway, SpotBugs with
  security rules, forbidden-apis, dependency-vulnerability + license/notice, revapi/japicmp
  after N7.3, and cleaning `-Xlint:all` warnings) would fail the build on an unknown backlog and
  pull in several plugins, so it is deferred to docs/follow-up.md (N1.9 section) to land
  report-first, then gated.
- [x] **N1.10** Reconciled the README status and the C0.6-C0.8 note with the implemented
  build: rewrote the README "Status" (was "no usable driver code yet"; now describes the
  working core + JDBC layer, TLS, SCRAM with channel binding, and Testcontainers integration
  tests), listed all five real modules (adding `pg-java-pgjdbc-compat` and `pg-java-coverage`),
  fleshed out the JDBC module description, and corrected the stale C0.8 note (the ASCII gate
  landed with N1.8). The C0.6-C0.8 checkboxes were already `[x]` and verified accurate against
  the pom, `docs/dependencies.md`, and `.editorconfig`.
- [x] **N1.11** Fixed analysis-004 F1 (Critical): a multi-statement simple query whose
  trailing statement failed after an earlier `CommandComplete` had its `ErrorResponse`
  silently discarded by `PullResultStream.drainToReadyForQuery`, reporting success while the
  server rolled back the implicit transaction. The drain now captures the first
  `ErrorResponse` and `completeAndRelease` throws it after the cycle finishes (connection
  released, not marked broken), covering the execute-time, final-`next()`, and early-`close()`
  paths. (unit: 3 mock-server sequences in `CoreConnectionExecuteTest`; it:
  `MultiStatementErrorIT` verifies the 23505 throw + full rollback and the
  `SELECT 1; SELECT 1/0` next()-throw against a real server)

- [x] **N1.12** analysis-006 review findings (F1-F12): the fourth-round deep review
  reconciled the plan against current code. It confirmed the stale-note fixes folded in
  above (C19.1/C23.13 tests exist, N5.3 array rewrite landed, N5.7 P2/P5 landed, C24.2/C24.4
  landed via N1.7/N1.9) and surfaced the following open items. Each F below is confirmed
  against current code unless marked PLAUSIBLE; the security/layering/breadth ones
  cross-reference their owning milestone rather than duplicating work. DONE: F1-F7 and F9 are
  fixed here or under N1.13 (F6/F9 via A7-F6/A7-F1+F2), F12's stale javadoc is corrected; the
  layering/breadth findings F8/F10/F11 are confirmed and routed to their owning milestones
  (N4.4/N3.4/N4.3), which remain open and carry the actual fix.
  - [x] **F1** (High): rewritten array-batch failures do not clear `parameterBatch` --
    `PgPreparedStatement.executeArrayBatch` cleared only after a successful execute, so a
    failed rewritten batch survived and was retried. RESOLVED: the array-rewrite execute now
    clears `parameterBatch` in a `finally` (mirroring the per-element path in
    `executeLargeBatch`), so a caught `BatchUpdateException` cannot re-run the batch. (it:
    `BatchArrayRewriteIT.failedRewrittenBatchIsClearedNotRetried`, a
    `rewriteBatchUsingArrays=on` failure-clearing test parallel to the per-element batch ITs)
  - [x] **F2** (High): the generated-key `RETURNING` rewrite still appends inside a trailing
    comment (the open C23.11 follow-up) -- `appendReturning` trimmed whitespace/`;` but not
    line/block comments, so `RETURNING` landed inside a `-- comment` and keys came back empty.
    RESOLVED: added the lexer-based `SqlParser.endOfFirstStatement`, which walks tokens (stepping
    over string/quoted/dollar bodies as opaque units and skipping whitespace and line/block
    comments) and returns the index just past the last significant token, before any trailing
    comment or a top-level `;`. `appendReturning` now splices `RETURNING` there, so
    `INSERT ... -- c`, `INSERT ...; -- c`, and `INSERT ... /* c */` all keep the clause outside
    the comment. (unit: `SqlParserEndOfStatementTest`, `PgGeneratedKeysRewriteTest` trailing-comment
    cases)
  - [x] **F3** (Medium): `setObject(..., Types.BOOLEAN)` silently maps unrecognized strings to
    `false`. RESOLVED: `toBoolean` now accepts the explicit token sets (t/true/1/y/yes/on,
    f/false/0/n/no/off, case-insensitive, mirroring PostgreSQL boolean input) and throws
    `SQLException` on anything else, instead of defaulting unknown text to `false`. (unit:
    `PgPreparedStatementBooleanTest`)
  - [x] **F4** (Medium): `setUnicodeStream`/`setNCharacterStream`/`setNClob` ignore their
    declared length and read the entire stream/reader. RESOLVED: `setUnicodeStream(_,_,int)`
    now reads via `readN(x, length)`, and `setNCharacterStream(_,_,long)` /
    `setNClob(_,_,long)` route to the length-taking `setCharacterStream` overload instead of
    the drain-everything one, so all three honor the declared length and reject a short source
    (the length enforcement is unit-tested through `readN` under F5;
    `PgPreparedStatementStreamTest.readNRejectsShortStream` / `readNRejectsShortReader`).
  - [x] **F5** (Medium): `readN(InputStream,long)` accepts a short stream silently
    (`InputStream.readNBytes(n)` returns fewer bytes on EOF without throwing, despite the
    "reads exactly" comment). RESOLVED: `readN(InputStream,long)` now throws `SQLException`
    when the stream yields fewer than the declared bytes, and `readN(Reader,long)` throws when
    the reader ends before the declared character count; both javadocs drop the "(up to)"
    hedge. (unit: `PgPreparedStatementStreamTest.readNRejectsShortStream` /
    `readNRejectsShortReader`)
  - [x] **F6** (Medium): `CoreConnection.isValid(Duration)` and the NOTIFY listener poll both
    restored `config.socketTimeout()` in their `finally`, clobbering a live JDBC
    `setNetworkTimeout`. RESOLVED (with N1.13/A7-F6): core tracks an `effectiveReadTimeout`
    field (seeded from the config, updated by `setNetworkTimeout`) and both temporary overrides
    restore that value, not the immutable config default. (unit:
    `CoreConnectionNetworkTimeoutTest`)
  - [x] **F7** (Medium): ADR-0008's per-value pre-read cap is post-frame policy, not the
    pre-read allocation guard the ADR implies (see the ADR-0008 status note above and N2.11).
    RESOLVED via the doc-downgrade option: the message-length cap is the pre-read allocation
    guard, and the per-value cap is intentionally a fail-fast policy check on the already-capped
    frame (this is what N2.11 shipped). The ADR-0008 "Large single values" bullet is rewritten
    to state the two tiers accurately and the F7 status note is marked RESOLVED; no code change
    since the current behavior is the intended design.
  - [x] **F8** (Medium): strict layering is violated -- `pg-java-jdbc` `requires` protocol
    directly and imports protocol OIDs/status. ROUTED to **N4.4**, which has now RESOLVED it:
    jdbc references only core types (`core.Oids` re-export + `CoreConnection.inTransaction()`)
    and no longer `requires com.jackdb.pgjava.protocol`, restoring the strict layering.
  - [x] **F9** (Medium, PLAUSIBLE): the prepared-statement cache key omits parameter types
    despite ADR-0012 (see the ADR-0012 status note above). RESOLVED under N1.13/A7-F1+A7-F2,
    which escalated and subsumed this finding: the cache key now appends the declared
    parameter-type OID vector to SQL + search_path, and the same OIDs are declared in the
    promoted `Parse`, so the same SQL text with different parameter types resolves to distinct
    server statements. (unit: `StatementCacheParameterTypeTest`)
  - [x] **F10** (Medium): multiple result sets are still unimplemented -- `getMoreResults`
    hardcodes `return false`, so `execute("select 1; select 2")` loses the second result.
    ROUTED (not fixed in N1.12): owned by **N3.4** / docs/follow-up.md (a core ADR-0005
    `nextResult()`/auto-release change, still open); N1.12 only confirms and routes it.
  - [x] **F11** (Low-Medium): the pgjdbc compat surface is not drop-in -- several
    `PGConnection` methods throw `UnsupportedOperationException`/`SQLFeatureNotSupportedException`.
    ROUTED (not fixed in N1.12): owned by **N4.3** (still open), which implements the
    high-frequency extension methods (`setPrepareThreshold`, `getPrepareThreshold`, default
    fetch size, `cancelQuery`, `escapeLiteral`, `escapeIdentifier`, `addDataType`) before
    claiming drop-in; N1.12 only confirms and routes it.
  - [x] **F12** (Low): `PgDatabaseMetaData` Javadoc is stale (says catalog methods are empty)
    and ~11 secondary methods (getProcedureColumns, getFunctionColumns, the *Privileges,
    getBestRowIdentifier, getAttributes, getPseudoColumns, getClientInfoProperties, ...) still
    return shaped-empty results. RESOLVED (doc half, = the stale javadoc A7-F10(d) pointed at):
    the class javadoc now states that the primary catalog methods run real `pg_catalog` queries
    (N3.3) and enumerates the secondary methods that still return shaped-empty results; the
    conformance matrix already records this split (FULL for the catalog queries, DEFERRED for
    the secondary methods). Actually *implementing* those ~11 secondary methods remains the
    open **N3.3** work.

- [x] **N1.13** analysis-007 due-diligence audit findings: the fifth-round external audit
  (full read of the plan/ADRs/core classes + a live exercise of the built driver against
  PostgreSQL 16.14) confirmed the plan's checkbox honesty but surfaced the following (all
  eleven findings A7-F1..A7-F11 now RESOLVED). The
  numbering is analysis-007's own F1-F11 and does **not** align with N1.12's F1-F12 above;
  each is confirmed against current code unless marked PLAUSIBLE.
  - [x] **A7-F1** (High, live-reproduced -- ESCALATES N1.12 F9): prepared-statement
    promotion drops declared parameter-type OIDs, changing query semantics at
    `prepareThreshold`. Below the threshold the unnamed path declares codec-derived OIDs
    (`CoreConnection.java:204`); at/above it `prepare()` sends `new int[0]`
    (`CoreConnection.java:293`) and the server re-infers. Live: `SELECT $1 + 1` with
    `5_000_000_000L` succeeds 4x then fails `value "5000000000" is out of range for type
    integer` on execution 5; a result column flips oid 20/Long -> oid 23/Integer at the
    threshold (ClassCastException fuel); and success/failure itself flips for
    varchar-vs-inferred queries (`operator does not exist` -> `operator is not unique`).
    RESOLVED: `executeCached` now encodes the parameters once, and the resulting declared
    OID vector feeds both the cache key (F2) and the `Parse` sent when the statement is
    promoted (`prepare(sql, declaredParameterOids)`), so the same OIDs are declared below
    and above the threshold and promotion cannot change parameter typing or result column
    types. (unit: `StatementCacheParameterTypeTest.promotedParseDeclaresParameterOids`)
  - [x] **A7-F2** (Medium, = N1.12 F9): the statement-cache key omits parameter types
    (`CoreConnection.java:234`, `sql + '\0' + search_path`), violating ADR-0012. Today
    masked by F1 discarding types entirely; once F1 declares OIDs the key MUST grow the OID
    vector or a second type-profile will Bind against a statement parsed for the first.
    RESOLVED with F1: `cacheKey(sql, parameterOids)` appends the declared OID vector to the
    SQL + search_path key, so the same SQL text with different Java parameter types resolves
    to distinct server statements. (unit:
    `StatementCacheParameterTypeTest.differentParameterTypesReprepareUnderDistinctKeys`)
  - [x] **A7-F3** (Medium, live): user-defined ARRAY types (enum[]/composite[]/domain[])
    never decode -- `TypeCache.queryAndRegister` (`TypeCache.java:60-71`) switched on typtype
    e/d/c only, so an array type (typtype 'b', typcategory 'A') fell into the raw text
    fallback. `SELECT ARRAY['sad','ok']::mood[]` returned the literal `{sad,ok}` as a String
    and JDBC `getArray` yielded no elements, contradicting C10.8's `[x]`. RESOLVED:
    `queryAndRegister` now also selects `typelem`/`typcategory`, and when typcategory is 'A'
    it resolves the element codec and registers an array codec over it via the new
    `UserTypeCodecs.arrayCodec(oid, element)` (reusing the built-in `ArrayCodec`). The
    element resolves through the same recursion, so enum[]/composite[]/domain[] all decode.
    (unit: `UserTypeCodecsTest.arrayDecodesUserEnumElements` /
    `arrayDecodesUserCompositeElementsWithNulls`; it: `UserDefinedTypesIT`
    `userDefinedEnumArrayDecodes` / `userDefinedCompositeArrayDecodes`)
  - [x] **A7-F4** (Medium-Low; absence CONFIRMED, stale-decode consequence PLAUSIBLE): the
    type cache had no DDL invalidation despite ADR-0011 and its own javadoc -- `clear()` was
    reachable only from `CoreConnection.reset()`, and the session-command hook cleared only
    the statement cache. `ALTER TYPE ... ADD ATTRIBUTE` (same OID) then left a stale field
    list that mis-mapped composite columns. RESOLVED: `SessionCommands.invalidatesTypeCache`
    now detects a same-connection DROP/ALTER of a TYPE or DOMAIN and any DISCARD, and the
    renamed `invalidateCachesForSessionCommand` clears the type cache on those (in addition to
    the statement cache), so a subsequent decode re-resolves. A public
    `CoreConnection.invalidateTypes()` is added for DDL the driver cannot observe (another
    connection). The `TypeCache`/`resolveType` javadocs, ADR-0011, and C10.9 are corrected to
    describe exactly this (same-connection DDL + DISCARD + reset + explicit; cross-connection
    same-OID alter needs reset/invalidateTypes). (unit:
    `SessionCommandsTest.typeAffectingDdlAndDiscardInvalidateTypeCache`; it:
    `UserDefinedTypesIT.alterTypeInvalidatesCompositeCache`)
  - [x] **A7-F5** (Medium-Low): query cancellation always opened a PLAINTEXT side connection,
    which never negotiated TLS. In TLS-only deployments (TLS-terminating proxies, some managed
    PG, stunnel-fronted servers) `Statement.setQueryTimeout`/`cancel` silently never reached
    the backend and a runaway query ran to completion; pgjdbc cancels over the same SSL
    configuration. RESOLVED: `CoreConnection.cancel()` passes the connection's live
    `channel.isTls()` into `Cancellation.cancel(..., useTls)`, and the side connection now
    negotiates TLS when the connection is encrypted -- direct negotiation upgrades immediately,
    the PostgreSQL negotiation sends `SSLRequest` first, both reusing the connection's
    `SslNegotiation` and TLS material via `TlsNegotiator`. A Unix-socket cancel stays plaintext
    (never TLS). (unit: `CancellationTest.cancelOverTlsNegotiatesSslFirst`; it:
    `CancellationTimeoutIT.cancelsOverTls`)
  - [x] **A7-F6** (Medium, = N1.12 F6): `isValid(Duration)` and the NOTIFY listener restored
    `config.socketTimeout()` in their `finally`, clobbering a live JDBC `setNetworkTimeout`.
    RESOLVED (also closes N1.12 F6): `CoreConnection` tracks an `effectiveReadTimeout` field
    seeded from `config.socketTimeout()` and updated by `setNetworkTimeout`; both temporary
    overrides (the bounded `isValid` probe, the listener poll tick) restore that field instead
    of the immutable config default. (unit:
    `CoreConnectionNetworkTimeoutTest.isValidPreservesLiveNetworkTimeout`)
  - [x] **A7-F7** (Low-Medium): read/write buffers never shrank --
    `FrameReader.ensureWritable` grew and never released, and `PgWriteBuffer.reset()` zeroed
    length but kept capacity. One 512 MB row (under the 1 GiB default cap) permanently pinned
    a >=512 MB `byte[]` per connection; a 50-connection pool that ever saw such rows retained
    ~25 GB, violating ADR-0008's "big transient allocations are released promptly." RESOLVED
    with shrink-on-idle: `PgWriteBuffer.reset()` releases a buffer grown past 1 MiB back to
    64 KiB (the drained-bytes contract makes this safe), and `FrameReader.shrinkIfIdle()`
    does the same for the inbound buffer when it is fully consumed -- wired through
    `ProtocolDecoder`/`WireChannel.shrinkReadBuffer()` and called from
    `CoreConnection.onQueryComplete` (the return-to-idle point). Distinct from N1.12 F7 (the
    per-value pre-read cap). (unit: `FrameReaderTest.shrinksOversizedBufferWhenIdle` +
    pending-bytes/small-buffer guards; `PgWriteBufferTest.resetShrinksOversizedBuffer`)
  - [x] **A7-F8** (Low test-reliability + possible hidden product race):
    `PgConnectionsTest.loginTimeoutFiresWhenAuthStalls` leaked a thread-interrupt flag under
    full-suite runs in the auditor's environment (passed in isolation; likely environmental --
    the audit substituted JUnit 5.9.1 for the project's 5.10+ on a slow sandbox, and the suite
    is green here under the real build). The audit's identified real-race half is RESOLVED:
    `PgConnections.connectSingle` caught only `RuntimeException`, so an `Error` escaping the
    handshake skipped `deadline.finish()` and left the login timer armed to interrupt a thread
    that had moved on. `connectSingle` now disarms the deadline in a `finally` on every
    non-RuntimeException exit. (unit: `PgConnectionsTest.handshakeErrorDisarmsTheLoginTimer`,
    which injects an `Error` during auth and asserts no interrupt fires past the loginTimeout)
  - [x] **A7-F9** (Low): `PgResultSet` date text-fallback truncated BC eras and 5-digit
    years -- `t.substring(0, Math.min(10, t.length()))` then `LocalDate.parse` silently
    turned `"0100-01-01 BC"` into AD `0100-01-01` and threw on `"10000-01-01"`. Only
    reachable when the codec yields a non-`java.time` value (unknown-type text fallback).
    RESOLVED: a new `parsePgDate` strips a trailing " BC" (applying `IsoEra.BCE`), takes the
    date portion of a timestamp text, and parses the year with a 4-10 digit formatter
    mirroring the core `TemporalCodecs` grammar. (unit: `PgResultSetDateParseTest`)
  - [x] **A7-F10** (Low individually, Medium collectively -- doc drift): (a) ADR-0004 said
    supported majors 18..14, but the IT harnesses and version-gated code target down to
    9.1; (b) `docs/jdbc-conformance-matrix.md` rows for `createArrayOf` /
    `setNetworkTimeout` (and, on re-check, `setArray`, `setQueryTimeout`/`setMaxFieldSize`,
    and `getDriverName`) contradicted the code, and `JdbcConformanceMatrixTest` guarded only
    the UNSUPPORTED set; (c) the ADR index still enumerated 0001..0013; (d) the
    `PgDatabaseMetaData` javadoc (= N1.12 F12) and the `TypeCache` javadoc (= A7-F4) were
    stale. RESOLVED: (a) ADR-0004's "Supported servers" now states both tiers -- maintained
    CI matrix 14-18, capability-gated floor 9.1 (F10a status note); (b) the five drifted rows
    are regenerated to FULL/LIMITED with file:line notes, and `JdbcConformanceMatrixTest`
    now pins the connection-free reclassified rows (`getDriverName`, `createArrayOf`
    element-name resolution) so they cannot drift back; (c) ADR-0014 and ADR-0015 are added
    to the `docs/adr/README.md` index and summarized inline in this plan; (d) the `TypeCache`
    javadoc was corrected under A7-F4, and the stale `PgDatabaseMetaData` javadoc is tracked
    by N1.12 F12 (fixed there).
  - [x] **A7-F11** (tracked residuals; promote one to a milestone): 0A000 transparent
    re-prepare inside an explicit transaction surfaces a confusing 25P02; SQLSTATE 26000 is
    not retried; and `deallocate` no-ops while the connection is busy, leaking the
    server-side statement for the connection's life. All are in docs/follow-up.md. RESOLVED:
    the busy-deallocate server-side statement leak is promoted from the `docs/follow-up.md`
    paragraph to a numbered milestone item, **N1.14** above (since FIXED there via the
    deferred-deallocation queue, analysis-011 F2). The 25P02 and 26000-retry residuals are
    now promoted to N1.17 (A12-M9/A12-M10).

- [x] **N1.14** Prepared-statement deallocate leaks a server-side statement when the
  connection is busy (promoted from `docs/follow-up.md` per analysis-007/A7-F11, originally
  analysis-004 Medium/Low). `CoreConnection.deallocate(...)` early-returns while the
  connection is `busy` (mid-stream), so a prepared statement evicted from the cache -- or
  explicitly closed -- while a result stream over a *different* statement is still open never
  sends its `Close`/`Sync`, and the server-side prepared statement leaks for the life of the
  connection. Not a purely-local fix: it needs a deferred-deallocation queue drained at the
  next idle point (after the busy stream releases), care not to reorder against an in-flight
  extended-protocol exchange, and a mock or live-server test proving the deferred `Close`
  reaches the wire. The adjacent cache items (byte-budget vs entry-count LRU; the eviction
  `Close`+`Sync` on the idle cache-miss path) are intentional/tracked under the C12.2
  correction, not part of this item. RESOLVED (analysis-011 F2, commit daccd44):
  `CoreConnection.deallocate` queues the statement name into `pendingDeallocations` when
  the connection is busy or listening, and `flushPendingDeallocations` drains the queue
  (Close + Sync) at the next idle boundary; a drain failure marks the connection broken,
  and `reset()`/DISCARD clear the queue. (unit: `DeferredDeallocationTest`; it:
  `PreparedStatementLifecycleIT`)

- [ ] **N1.15** analysis-008 audit findings: the sixth-round review (a full static read plus a
  build-environment audit). Its findings are numbered F1-F12 and are **its own** numbering,
  prefixed `A8-F*` here (unrelated to the `A7-F*` numbering in N1.13). Most were already tracked
  elsewhere; only three are new work (A8-F1, A8-F6, A8-F4). Ordered broken-first, then hardening.
  - [x] **A8-F1** (High, CONFIRMED -- new): Unix-domain sockets silently ignored read/network
    timeouts. `Transport.setReadTimeout` is a default no-op (`Transport.java:43`) and
    `UnixSocketTransport` did not override it, so over a Unix socket JDBC `setNetworkTimeout` and
    the bounded `isValid(timeout)` did not bound a stalled read (TCP/TLS do). RESOLVED:
    `UnixSocketTransport.setReadTimeout` now switches the `SocketChannel` between blocking (no
    timeout armed -- the default, an immediate Loom-friendly blocking read) and non-blocking (a
    deadline-bounded poll that parks between attempts with `LockSupport.parkNanos`, backing off to
    a 10ms cap). A `Selector` was rejected because its native poll runs inside `synchronized` and
    would pin a virtual thread (ADR-0001); the poll is **non-destructive** (throws
    `PgTimeoutException`, leaves the channel open with buffered bytes intact) to match
    `SO_TIMEOUT`, so the NOTIFY listener poll tick and bounded `isValid` resume on the next read.
    (unit: `UnixSocketTransportTest.readTimesOutWithoutClosingTheChannel` /
    `blockingReadHasNoTimeoutByDefault`)
  - [x] **A8-F6** (Medium, CONFIRMED -- new): `ConnectionStringParser.parseKeyValue` accepted an
    unterminated quoted value. The quote loop exited at end-of-input and then unconditionally
    `i++` past a closing quote that was never found, so `host='localhost port=5432 user=x` was
    swallowed whole as one quoted host value instead of being rejected -- diverging from libpq and
    hiding a config typo. RESOLVED: the loop now tracks whether the closing quote was seen (a
    trailing `\` before end-of-input therefore also fails, since the escaped quote is consumed as
    a literal) and throws `PgConfigurationException` naming the key when it was not. (unit:
    `ConnectionStringParserTest.rejectsUnterminatedQuotedValue` /
    `rejectsTrailingBackslashInQuotedValue`)
  - [x] **A8-F4** (Medium-Low, CONFIRMED -- new, hardening): `BackendKeyData.decode` accepted any
    remaining payload length as the secret, including zero, so a server sending a PID with no
    secret was accepted and a later `CancelRequest` encoded an empty key rather than failing at
    decode. RESOLVED: `decode` now throws `ProtocolException` when the secret is shorter than 4
    bytes; the upper bound is intentionally left uncapped so an opaque middleware key longer than
    256 bytes still round-trips unchanged (`BackendKeyData` javadoc / ADR-0004), i.e. the spec's
    4..256 range is enforced only at the lower bound. (unit:
    `SessionMessagesTest.backendKeyDataRejectsSecretShorterThanFourBytes` /
    `backendKeyDataAcceptsOversizedOpaqueSecret`)
  - [ ] Already tracked elsewhere (no new N1.15 work, listed for traceability): JDBC multiple
    result sets (A8-F2 = **N3.4** / N1.12 F10 / C23.6 correction); busy-deallocate server-side
    leak (A8-F3 = **N1.14**); pgjdbc-compat `PGConnection` methods that throw (A8-F5 =
    **N4.3** / N1.12 F11); COPY-IN per-chunk flush (A8-F9 = **N5.7 P6**); and `CommandComplete`
    tag re-parse on every accessor (A8-F10 = **N5.7 P11**).
  - [ ] Already documented (honesty notes exist, no code change intended): the C7.3 TLS
    test-coverage gap (A8-F7, carried in the C7.3 note) and the 0.20 JaCoCo floor being a
    regression tripwire rather than an assurance gate (A8-F8, carried in the C24.4 / N1.9 notes,
    with module ratchets tracked separately).
  - [ ] **A8-F11** (Low): `PgPooledConnection.add/removeStatementEventListener` are no-ops
    (statement pooling is unimplemented). Record this as a DELIBERATELY-UNSUPPORTED row in the
    JDBC conformance matrix (C23.15) instead of a silent code comment; implement only if
    statement pooling is ever added.
  - [ ] **A8-F12** (Low, PLAUSIBLE): concurrent misuse of one `Connection` is guarded only by
    the `busy`/`listening` flags, not a general owner guard. Optional debug-mode owner/use guard
    on public entry points, keeping the single-thread contract; deferred to N6 ergonomics/
    hardening, noted here for traceability only.

- [ ] **N1.16** analysis-009 audit findings: the seventh-round source audit (Maven again absent, so
  static-only) surfaced four confirmed batch/type correctness holes plus doc-drift. Prefixed
  `A9-F*`; ordered broken-first. A9-F1/A9-F2 are correctness holes inside the N5.2 batch-pipelining
  primitive, so they qualify that item's completion.
  - [x] **A9-F1** (High, CONFIRMED -- new): the pipelined `executeBatch` silently discarded result
    rows. `CoreConnection.readBatchWindow` treated a `DataRow` as ignorable, so a batched row-returning
    statement (`SELECT ?`, or `INSERT ... RETURNING` off the generated-keys path) was reported as a
    row-count batch instead of failing per the JDBC contract (a batch element that returns a ResultSet
    must raise `BatchUpdateException`). RESOLVED: `readBatchWindow` now records a client-side error on a
    `RowDescription`/`DataRow` (via `ServerErrors.client`, SQLSTATE `0100E` / "A result was returned when
    none was expected." for pgjdbc parity), drains the window to `ReadyForQuery`, and throws
    `PgBatchException` so the JDBC layer raises `BatchUpdateException`. (unit:
    `CoreConnectionBatchTest.rowReturningBatchElementFails`; live ITs for `SELECT ?` /
    `INSERT ... RETURNING` remain to add.)
  - [x] **A9-F2** (High, CONFIRMED -- new): the pipelined `executeBatch` parsed the named statement
    once using only the first element's declared OIDs (`encoded[0].typeOids()`), then bound every later
    element through it. A batch whose rows differ in Java parameter type (e.g. `setInt` then `setLong`
    for a `bigint` column) bound later rows against a statement parsed for the first row's types -- the
    same defect class A7-F1/F2 fixed on the single-execute path, now in the batch path. RESOLVED:
    `executeBatch` splits the batch into maximal consecutive runs of identical type-OID profiles and
    parses each run under its own named statement with that run's OIDs, so a uniform batch stays a
    single Parse while a heterogeneous one binds every row through a correctly-typed statement. (unit:
    `CoreConnectionBatchTest.heterogeneousBatchParsesPerTypeProfile`; live ITs for mixed
    Integer/Long / String/typed-null / array element-type changes remain to add.)
  - [x] **A9-F3** (Medium, CONFIRMED -- new): the batch byte-window bounded outbound/in-flight bytes,
    not heap -- `executeBatch` encoded the entire batch into an `Encoded[]` before computing any
    window, so a very large batch allocated all parameter payloads up front. RESOLVED
    (analysis-011 F1, commit cac907c): `executeBatch` now resolves and encodes one parameter set
    at a time, write-through into the wire buffer as each window is built, so no whole-batch
    `Encoded[]` is materialized and the byte budget bounds heap as well as in-flight bytes.
    (unit: `CoreConnectionBatchTest`)
  - [ ] **A9-F4** (Medium, CONFIRMED -- new): `setShort`/`setByte` bind as int4, bypassing `Int2Codec`.
    `PgPreparedStatement.setShort`/`setByte` cast to `int`, and non-null `setObject(..., Types.SMALLINT)`
    coerces to `Integer`, so a `smallint` parameter declares int4 -- observable with overloaded
    `f(smallint)`/`f(integer)`. Fix: bind `Short` for `setShort`; decide and document `setByte`
    (int2 vs int4); make non-null `setObject(..., Types.SMALLINT)` produce a `Short`/typed value.
    (unit + it)
  - [ ] **A9-F5** (Medium -- doc): N3.3 was checked "Full `DatabaseMetaData` catalog queries" while
    ~11 secondary methods (getProcedureColumns/getFunctionColumns/the *Privileges/
    getBestRowIdentifier/getAttributes/getPseudoColumns/getClientInfoProperties/super-types+tables)
    still return shaped-empty results. RESOLVED as a rename: N3.3 is retitled "Primary ..." (the primary
    queries are done and tested); implementing the secondary methods (or recording them as DEFERRED
    rows in the conformance matrix, C23.15) remains open.
  - [ ] **A9-F6** (Medium -- doc/metadata): the compat POM and `module-info` still describe a "drop-in"
    surface while several `PGConnection` methods throw (`addDataType`, prepare-threshold, default fetch
    size). Change the POM/`module-info` wording to "migration aid" (the README was already softened
    under N4.6); implementing the vendor ring is N4.3. Consider a metadata-consistency test so the
    wording cannot drift back.
  - [ ] Already tracked / posture (no new N1.16 work): the busy-deallocate leak (A9-F7 = **N1.14**);
    the opportunistic non-validating `sslmode=prefer` default (A9-F8) is the documented
    libpq-compatible posture (ADR-0009) -- the actionable half is an opt-in strict verify-full
    `secure` profile, tracked under **N2**; and `PgPooledConnection` statement-event-listener no-ops
    (A9-F9 = the A8-F11 conformance-matrix item under N1.15). The ADR-0004 support-floor question
    (8.4 vs 9.1) is an open decision (below), not a code fix.

- [ ] **N1.17** analysis-012 audit findings: the tenth-round comprehensive audit (full
  build + `-Pintegration-tests` run, both green, plus eleven deep-read passes;
  `docs/analysis-012.md` carries file:line evidence for every item). Zero Critical.
  Prefixed `A12-*`, numbered to match the report's findings list; ordered by severity.
  A12-H1 (CI never executed) is N1.6 itself; A12-M5/A12-M16 route to **N4.7**; A12-M18
  (untested shipped surfaces) is **N1.18** below.
  - [ ] **A12-H2** (High, CONFIRMED): the shared `QueryTimers` scheduler is a single
    thread and the cancel action it runs performs blocking network I/O (TCP/TLS connect +
    write); the Unix-socket cancel connect has no timeout at all. One hung cancel target
    delays or permanently disables every query timeout and login deadline JVM-wide. Fix:
    the timer task only spawns a virtual thread that runs the cancel; bound the
    Unix-socket cancel connect. (unit + it)
  - [ ] **A12-H3** (High, CONFIRMED): JDBC `getObject` returns java.time types
    (`LocalDateTime`/`OffsetDateTime`/`LocalDate`/`LocalTime`) for date/time/timestamp(tz)
    columns where JDBC Appendix B and pgjdbc return `java.sql.Timestamp`/`Date`/`Time`
    (`PgResultSet.getObject`), so ported apps that cast throw `ClassCastException`. Fix:
    remap by column OID in `getObject(int)`; java.time stays reachable via
    `getObject(col, Class)`. (unit + it)
  - [ ] **A12-H4** (High, CONFIRMED): `SqlParser.expandEscape` throws
    `IllegalArgumentException` for an unrecognized JDBC escape and neither
    `PgConnection.nativeSQL` nor the `PgPreparedStatement` constructor path wraps it, so
    `prepareStatement("{limit 10}")` crashes with an unchecked exception instead of
    `SQLException`. Fix: wrap as `SQLSyntaxErrorException`; decide whether `{limit}`
    passes through as `LIMIT`. (unit)
  - [ ] **A12-M6** (Medium, CONFIRMED): ADR-0010's "clear outbound auth buffers after
    flush" clause is violated -- `PgWriteBuffer.reset()` only resets the length, so
    cleartext/MD5 password bytes persist in the reusable per-connection encoder array.
    Fix: zero the buffer after auth-phase flushes. (unit)
  - [ ] **A12-M7** (Medium, CONFIRMED): binary-format numeric NaN/+-Infinity throws from
    `getString` on the prepared/binary path while simple-query text mode returns "NaN"
    (NumericCodec sign words 0xC000/0xD000/0xF000 + `SimpleRow.getString` routing through
    the codec). Fix: special-case the non-finite sign words for the string path; the
    `BigDecimal` path keeps throwing. (unit + it)
  - [ ] **A12-M8** (Medium, CONFIRMED): invalid server bytes silently decode to U+FFFD
    (`new String(bytes, charset)` in `AbstractCodec.asText`/`SimpleRow.getString`;
    `PgEncodings` falls back to UTF-8 for unknown names), contradicting the fail-loudly
    principle -- SQL_ASCII databases silently corrupt. Fix: `CharsetDecoder` with
    `CodingErrorAction.REPORT` wrapped in `PgException`; warn or fail on a `SQL_ASCII`
    server encoding at bootstrap. (unit + it)
  - [ ] **A12-M9** (Medium, CONFIRMED; promotes the A7-F11 25P02 residual): the 0A000
    transparent re-prepare retries inside an already-FAILED explicit transaction, so the
    retry's Parse fails 25P02 and masks the original error. Fix: retry only when
    `transactionStatus != FAILED`; add the currently-missing 0A000 test. (unit + it)
  - [ ] **A12-M10** (Medium, CONFIRMED; promotes the A7-F11 26000 residual): app-issued
    `DEALLOCATE ALL` is not detected (`SessionCommands.invalidatesStatementCache` matches
    only DISCARD/SET/RESET), so a promoted statement then fails with 26000, unrecovered.
    Fix: match `deallocate`, or also treat 26000 as re-preparable. (unit + it)
  - [ ] **A12-M11** (Medium, CONFIRMED): `executeBatch` lacks the unbusy-on-encode-failure
    guard the single-statement paths have; a codec throwing during write-through append
    leaves an actually-idle connection permanently busy. Fix: mirror the
    `catch (RuntimeException)` guard (unbusy if nothing flushed, broken if mid-window).
    (unit)
  - [ ] **A12-M12** (Medium, CONFIRMED): query-timeout disarm uses `future.cancel(false)`,
    so an already-running cancel task can deliver its `CancelRequest` after the connection
    moved on and kill the next query with 57014 (`LoginDeadline.finish` already solves this
    exact race with `future.get()`). Fix: wait for the in-flight task on disarm, or check a
    per-query epoch inside the timer action. (unit)
  - [ ] **A12-M13** (Medium, CONFIRMED): the compat module's JVM-global exception factory
    (`PgExceptionFactories.install(PSQLException::from)` in the compat `Driver` static
    block) flattens every native-driver `SQLException` subtype in the same JVM --
    `catch (SQLTimeoutException)` and `catch (SQLIntegrityConstraintViolationException)`
    stop matching once anything touches `org.postgresql.Driver`. Fix: SQLSTATE-class-
    appropriate `PSQLException` subtypes, or scope the factory per connection. (unit)
  - [ ] **A12-M14** (Medium, CONFIRMED): the Calendar-parameterized temporal getters and
    setters ignore the Calendar (`PgResultSet.getDate/getTime/getTimestamp(col, cal)`,
    `PgPreparedStatement.setDate/setTime/setTimestamp(idx, x, cal)`), shifting values by
    the JVM zone vs pgjdbc. Fix: honor the Calendar zone in the conversion. (unit + it)
  - [ ] **A12-M15** (Medium, CONFIRMED): maxRows/fetchSize are not applied on the
    scrollable/materialized branch (`PgStatement.consume`), so `TYPE_SCROLL_INSENSITIVE`
    plus `setMaxRows(10)` drains the entire result into memory. Fix: cap during the
    materializing drain. (unit + it)
  - [ ] **A12-M17** (Medium, PLAUSIBLE): while the background notification listener runs,
    it mutates `warnings` (plain `ArrayList`) and `runtimeParameters` (plain
    `LinkedHashMap`) that the owner thread may concurrently read -- `warnings()` can throw
    `ConcurrentModificationException`, map reads can tear. Fix: concurrent collections for
    those two; volatile `sessionState`. (unit)
  - [ ] **A12-LOW** (Low cluster, one sweep; details at analysis-012 findings 19-25):
    SNI suppressed for hostnames starting with a digit (`TlsContexts.isLiteralAddress`
    first-char heuristic); BC/year-0 `LocalDate` text-encodes to forms PostgreSQL rejects
    (needs era-aware " BC" formatting -- decode already handles BC); int-overflow
    wrong-exception paths in the `FrameReader.ensureWritable` fast path and the
    `PgWriteBuffer.writeBytes` bounds check (compute in long); `PasswordMessage` skips the
    embedded-NUL check other C-string writers enforce; `getString` differs between text
    and binary wire formats for the same value (bool "t" vs "true", timestamp space vs
    'T', date infinity spelling); money decode silently wrong under non-C `lc_monetary`;
    interval ISO parse overflows int on huge hour counts; `SimpleRow` binary fast paths
    skip length validation; binary array decode lacks an ndim/dims sanity cap;
    `PgDriverTest` missing `@Isolated` (AGENTS.md violation); stale `PgResultSet` class
    javadoc ("never updatable"); `refreshRow` silently no-ops; `setClientInfo` ignores
    unsupported properties instead of raising `SQLClientInfoException`; statement
    warnings are connection-scoped rather than per statement; the query timeout has no
    second stage (socket close after a grace) if the cancel never lands.

- [ ] **N1.18** Close the shipped-but-untested surfaces (analysis-012 A12-M18 plus the
  corrected test-kind labels). Each sub-item is test work only -- the code exists; the
  risk is that a regression in any of them ships with no signal.
  - [ ] `DatabaseMetaData` catalog ITs: exercise the seven hand-written pg_catalog
    queries (getTables/getColumns/getPrimaryKeys/getImported-/getExportedKeys/
    getProcedures/getFunctions/getUDTs) against a real server; fix the false
    `PgDatabaseMetaDataTest` javadoc. (it)
  - [ ] `PgSimpleDataSource` functional test: obtain a connection and cover the
    property-to-config mapping (host/port/db/ssl). (unit + it)
  - [ ] `targetServerType`/`loadBalanceHosts` selection: mock-server unit tests for the
    primary/secondary probe and preference order at minimum; an IT if feasible. (unit)
  - [ ] XA/pooling DataSource ring: `PgXADataSource`, `PgConnectionPoolDataSource`,
    `PgPooledConnection` currently have no test obtaining a connection. (unit + it)
  - [ ] TLS negative matrix (carries the C7.2/C7.3 gaps): expired certificate, mutual
    TLS (client cert/key incl. encrypted key), CRL, SNI assertion, TLS min/max pinning,
    custom `SSLContext`/`SSLSocketFactory` hook. (it)
  - [ ] The 0A000 re-prepare path (with A12-M9) and a DEALLOCATE-ALL-then-execute case
    (with A12-M10). (it)
  - [ ] A unix-socket IT against real PostgreSQL and a trust-auth IT (fixing the
    C5.7/C6.2 label corrections for real). (it)

Exit: green CI on the full PG matrix + PgBouncer; non-pinning test passing; zero known
High/Medium correctness findings (including analysis-006 F1-F7, analysis-007 F1-F5, the
analysis-008 Unix-socket-timeout and connection-string-parser findings (N1.15), the
analysis-009 pipelined-batch correctness findings A9-F1..F4 (N1.16), and the analysis-012
findings A12-H2..A12-M17 (N1.17)); the shipped-but-untested surfaces closed (N1.18);
coverage and ASCII gates enforced.

### N2 -- Secure by default, for real

Implementation security is largely sound. Round 3 surfaced one **High** regression
(N2.8) introduced by the N4.5 credential-provider feature -- now fixed. The remaining
work closes the posture-and-docs gap so "secure by default" is true.

- [x] **N2.1** Resolved M7 by reconciling ADR-0009's language with the shipped default:
  the ADR's Decision/Consequences no longer claim "validating defaults"/"secure by default"
  and now describe the `prefer` default accurately (opportunistic, non-validating,
  libpq-compatible), steering security-sensitive users to `verify-full` +
  `channel_binding=require`. Shipping a stronger *default* would break connections to servers
  without a trusted cert, so it is left as a deliberate product choice, not made here.
- [x] **N2.2** Resolved M2: the message cap now defaults to 1 GiB, not unlimited.
  `FrameReader`/`ProtocolDecoder` no-arg ctors default to `DEFAULT_MAX_MESSAGE_LENGTH`
  (1 GiB) and `PgConnectionConfig` defaults to `SizeLimits.defaults()`, so an unconfigured
  connection fails fast on an over-cap length prefix before buffering. 1 GiB accepts any
  legitimate single PostgreSQL value; `SizeLimits.unlimited()` remains the explicit opt-out.
  Unit-tested (`FrameReaderTest`, `SizeLimitsTest`); full integration suite still green.
- [x] **N2.3** `PgConnections.assemble` now emits a connect-time `WARN` when a session ends
  up unauthenticated -- plaintext (except `sslmode=disable`/local Unix socket) or
  encrypted-but-unvalidated TLS (`require`/`prefer`/`allow`) -- documenting that `require`
  encrypts but does NOT authenticate and steering to `verify-full` + `channel_binding=require`.
  The decision is a pure, unit-tested helper (`PgConnectionsWarningTest`); ADR-0009 updated.
- [x] **N2.4** Secret zeroing finished: `Secret.toUtf8Bytes` now zeroes its driver-owned
  intermediate encode buffer, and `SslMaterials.decryptPkcs8` clears the `PBEKeySpec`
  passphrase copy in a `finally`. The other `.chars()` sites are caller-owned aliases
  (KeyStore/KeyManagerFactory clone them), annotated do-NOT-zero. The `byte[]`-record
  identity semantics (M1) are documented in the message `package-info`. Unit-tested
  (`SecretTest`); TlsIT/DirectTlsIT confirm the encrypted-key path.
- [x] **N2.5** Negative-TLS + `require_auth` refusal matrix covered end-to-end against real
  servers: `TlsIT` untrusted-CA/hostname-mismatch/channel-binding-downgrade fail-closed
  (:86/:95/:116), `DirectTlsIT` prefer/disable refusals (:86/:97), `Md5AuthIT`
  `require_auth=md5` accept / `!md5` fail-closed (:98/:107), and new `RequireTlsOverPlaintextIT`
  asserting `sslmode=require` fails closed when the server declines TLS. Mutual-TLS (client
  cert) end-to-end needs elaborate cert-auth container setup and CI wiring -> deferred to
  docs/follow-up.md (N2.5 section); client-cert support itself is implemented in `SslMaterials`.
- [x] **N2.6** Protocol encoder/decoder hardening (analysis-002): validate 16-bit count
  fields before encoding (`Bind` parameter/format counts, `FunctionCall` args, and
  `Parse` parameter-type OIDs) via `FrontendMessage.requireShortCount` so
  > 65535 fails fast instead of silently truncating the frame; trailing-byte policy
  decided and enforced -- **strict** for fixed-shape backend messages (the empty-bodied
  control messages and the single-byte `ReadyForQuery` reject leftover payload in
  `ProtocolDecoder`), **lenient** for variable-shape messages so a future protocol minor
  version may append fields.
- [x] **N2.7** Malicious-server test matrix (analysis-002): the oversized/malformed-frame
  and SCRAM/channel-binding downgrade clauses are covered by pure-unit adversarial tests.
  Framing/size-limit: `FrameReaderTest` (length `< 4`, cap tripped before body read, boundary
  accept, over-cap rejected before allocating), `ProtocolDecoderTest` (unknown type byte,
  strict/lenient trailing-byte policy), and `FuzzDecodeTest` (40k seeded random streams surface
  only `ProtocolException`; a ~1 GiB declared length with a 5-byte header must not allocate).
  Channel-binding downgrade: new `ScramAuthenticationDowngradeTest` pins the
  `decideChannelBinding`/`nonPlus` decisions (mechanism-strip, require-without-TLS,
  require-without-binding-data, prefer-degrades, only-PLUS-offered). Deferred: the
  cancellation-race clause needs concurrency/transport wiring (a scripted server driving a
  `CancelRequest` against an in-flight query) -> docs/follow-up.md (N2.7 section). The
  `FrameReader.next()` `0x7FFFFFFF` overflow case is owned by N2.10.
- [x] **N2.8** Fixed the credential-provider secret-zeroing regression (analysis-003
  S1/S2/S5): added an `Authenticator.cleanup()` hook that `StartupOrchestrator.run()`
  calls in a `finally` around the whole handshake, so the driver-owned SCRAM secret (a
  password or a provider-minted bearer token) is zeroed on every exit -- including a
  failed login, which never reaches `finish()`. `ScramAuthentication.begin()` also releases
  the secret on its own throw paths (S2), and the MD5 `concat(password, username)` buffer
  is now zeroed (S5). Unit-tested (`ScramAuthenticationSecretTest`,
  `StartupOrchestratorCleanupTest`). (unit)
- [x] **N2.9** Hardened the reflective `authenticationPluginClassName` loader (analysis-003
  S3/S4). Native `PgDriver` now reads the class name only from the programmatic `Properties`
  (never the URL query; a URL-supplied name is ignored and stripped before core sees it), and
  both loaders (`PgDriver.loadAuthenticationProvider`, compat `AuthenticationPlugins.load`)
  resolve via `Class.forName(name, false, loader)` and check assignability to the seam
  **before** the class initializer or constructor runs. Documented the property as
  trusted-equivalent-to-code and documented that a bearer-token provider must reject a non-TLS
  connection (`context.isTls()`); hard TLS enforcement is deferred (the driver cannot tell a
  bearer token from a password, and real TLS state is known only inside the handshake -> tied
  to N2.1's default posture). Unit-tested: URL-query name ignored, and a gadget class's
  static-init/constructor proven not to run on rejection (`AuthenticationPluginLoadingTest`,
  `AuthenticationPluginAdapterTest`). Compat keeps URL sourcing for pgjdbc parity, relying on
  the pre-instantiation type check. (unit)
- [x] **N2.10** Fixed the `FrameReader.next()` integer overflow (analysis-004, F2).
  `frameLength` is now computed in `long`, and a typed frame whose total length exceeds
  `Integer.MAX_VALUE` fails fast with a `ProtocolException` instead of wrapping negative,
  bypassing the short-read guard, and allocating a ~2 GiB payload from a 5-byte header. Only
  reachable under `UNLIMITED` (the default 1 GiB cap from N2.2 trips first), so the two
  hardenings ship together. Tests (`FrameReaderTest`, `FuzzDecodeTest`) cover the `0x7FFFFFFF`
  typed boundary (rejected), the `0x7FFFFFFE` representable boundary (waits), and the typeless
  max-length case (not over-rejected), all under an unlimited cap. (unit)
- [x] **N2.11** Wired the opt-in per-value cap into the DataRow path (analysis-004, F4
  second half; the message-cap half was N2.2). `maxSingleValueLength` was accepted by
  `PgConnectionConfig` but `SizeLimits.checkValueLength` had no callers, so opting in silently
  did nothing. `PullResultStream.next()` now checks each non-null column before exposing the
  row; on violation the result drains to `ReadyForQuery` and the connection stays usable.
  Values are zero-copy slices of the message-cap-bounded frame, so this is a fail-fast policy
  check, not an allocation guard. (unit: oversized-value throw + reusable connection,
  at-cap + NULL columns pass, in `CoreConnectionExecuteTest`)
- [x] **N2.12** Closed the analysis-004 F5 loop: `StandardAuthenticator` now emits a WARN at
  the moment a cleartext password or MD5 digest is about to be sent over a non-TLS channel --
  before disclosure (unlike the post-connect N2.3 transport warning, which never fires if the
  connection dies after the harvest) and regardless of sslmode; Unix sockets exempt. Hard
  refusal remains opt-in (`require_auth=!password,!md5` or a TLS-guaranteeing sslmode) per the
  N2.1/N2.9 posture; the default gate stays deferred -> docs/follow-up.md (N2.9 section).
  (unit: warning matrix in `StandardAuthenticatorTest`; existing plaintext auth tests pin the
  no-refusal behavior)

Exit: defaults match the documented promise (or the promise is corrected); the
credential-provider secret-hygiene regression is closed; the security/TLS matrix and
the malicious-server matrix run in CI.

### N3 -- Feature-complete for mainstream apps

The breadth that blocks adoption. After N3 a typical Spring/Hibernate/Flyway app runs
unmodified on the JDBC layer.

- [x] **N3.1** Array / range / interval PARAMETER binding (the biggest functional gap).
  Interval encodes as ISO-8601 (`IntervalCodec.encodeAsText`); ranges/multiranges and
  arrays resolve their type OID from the runtime class of a bound value (element-type-keyed
  lookups on `CodecRegistry`, since the generic type is erased), render bounds/elements
  through the element codec, and fall back to the unspecified OID for undeterminable
  (empty/all-null) values. JDBC `Connection.createArrayOf` and `PreparedStatement.setArray`
  are implemented on top (`setObject` also routes `Array`/`List`). Unit-tested end to end;
  server round-trip ITs are tracked under N3.6.
- [x] **N3.2** Binary result format broadly (also a perf win). Done: the stable scalar
  codecs (bool, int2/int4/int8, oid, float4/float8, bytea) prefer binary via
  `Codec.preferredFormat()`; the prepared (describe-first) execute path requests per-column
  binary through `ResultFormatPolicy.forColumns` from the described result metadata; and
  `SimpleRow.getObject/get` plus `getString` (which the numeric getters route through) decode
  the per-column format. numeric/text stay text (no binary decoder / identical bytes), and the
  simple-query and unnamed fast paths remain text. Verified via `ResultFormatPolicyTest` and an
  end-to-end mock-server `SimpleRowBinaryDecodeTest`; a real-server wire-compat check (float/
  int/bytea edge values) is left to N3.6 integration. This unblocks N5.5.
  Correction (analysis-004, F9 resolved): `Int8Codec` originally claimed oid too, so binary
  oid (4 bytes) hit the 8-byte int64 decoder and every getter threw past prepareThreshold.
  oid now has a dedicated 4-byte unsigned codec (`OidCodec`, decodes to Long via
  `Integer.toUnsignedLong`; Long params still declare int8 by registration order). Audited:
  no other codec claims a wrong-width binary OID. (unit: `ScalarCodecsTest` incl. the
  unsigned >2^31 range; it: `OidBinaryDecodeIT` on the server-prepared binary path)
  Correction (analysis-004, F14 resolved): the temporal codecs (C10.5) and the format-aware
  `SimpleRow` getters had five decode/encode gaps -- `timestamptz` infinity threw, BC/wide-year
  values threw or corrupted ` BC` into `TBC`, infinity did not round-trip on encode,
  `SimpleRow.get(i,Class)` resolved a codec by the requested Java type (so `get(i,List.class)`
  on `text[]` picked `bool[]` and threw), and `getString` on a binary `bytea` returned
  bytes-as-chars. All fixed: infinity sentinels for `timestamptz`, custom `DateTimeFormatter`
  parsing for BC/wide years, infinity encode round-trip, column-OID-first decode in
  `get(i,Class)`, and the `\x` hex literal for binary `bytea`. Text-format only (binary temporal
  is still N5.5). (unit: `ScalarCodecsTest`, `SimpleRowBinaryDecodeTest`)
- [x] **N3.3** Primary `DatabaseMetaData` catalog queries (C23.16) replacing the empties.
  (Renamed from "Full" per analysis-009 A9-F5: the primary queries are done and tested --
  getTables/Columns/Schemas/Catalogs/PrimaryKeys/Imported+ExportedKeys/IndexInfo/TypeInfo/
  Procedures/Functions/UDTs run real `pg_catalog` queries -- but ~11 secondary methods
  (getProcedureColumns, getFunctionColumns, the *Privileges, getBestRowIdentifier,
  getAttributes, getPseudoColumns, getClientInfoProperties, super-types+tables) still return
  shaped-empty results, so the "full" claim was too strong. The secondary methods remain open,
  tracked under N1.16/A9-F5; the class Javadoc was corrected under N1.12 F12.)
- [ ] **N3.4** JDBC type cluster (M8): propagate type on `setNull`/
  `setObject(targetSqlType)`; multiple result sets; `CALL` procedures
  (`escapeSyntaxCallMode=call`); fix INOUT; generated-keys by column index;
  `RETURNING` for `WITH ... SELECT`. **Done:** type propagation -- a core `TypedNull`
  value declares an explicit OID for a NULL, and `setNull`/`setNull(...,typeName)`/a null
  `setObject(...,targetSqlType)` map the JDBC type (or type name) to it (an unmapped type
  stays untyped); a NON-null `setObject(...,targetSqlType)` now coerces the value to the Java
  type the JDBC `Types` code implies before binding (analysis-004 F18 half 2 -- so
  `setObject(1,"42",Types.INTEGER)` reaches the server as int4, not varchar; larger
  `TypedValue`-carrier server-cast route left as a follow-up); `RETURNING` for a data-modifying
  `WITH` landed with N3.7. **Remaining
  (deferred to N3.6 -- see `docs/follow-up.md`):** multiple result sets (a core ADR-0005
  auto-release contract change), `CALL`-procedure form + INOUT (needs `escapeSyntaxCallMode`
  and a live server), and generated-keys-by-column-index (needs result projection). None is a
  small, safe, locally-verifiable change, so they ride with the JDBC integration suite (N3.6).
- [x] **N3.5** JDBC conformance / triage suite (C23.15). The triage matrix
  (`docs/jdbc-conformance-matrix.md`) classifies every JDBC feature area (full / limited /
  deliberately-unsupported / deferred / N/A) grounded in code (the ~17
  `SQLFeatureNotSupportedException` throw-sites and the declared-supported areas), and
  `JdbcConformanceMatrixTest` pins the connection-free unsupported methods so the
  classification cannot silently drift. The SQL-executing conformance assertions ride with
  the JDBC integration suite (N3.6).
- [x] **N3.6** Integration tests over the JDBC layer and through PgBouncer. The JDBC IT
  harness is established -- `AbstractJdbcPostgresIT` hands out a real `java.sql.Connection`
  via Testcontainers (the jdbc module gained the Testcontainers test deps) -- with an initial
  suite green under `-Pintegration-tests`: `DriverConnectIT`, `ResultSetQueryIT`
  (getters/metadata/NULL + a prepared-statement binary wire-compat check that closes N3.2's
  deferred real-server verification), and `GeneratedKeysIT`. Remaining expansion (a
  PgBouncer-JDBC pass, scrollable/updatable and DatabaseMetaData ITs) is tracked in
  `docs/follow-up.md`.
- [x] **N3.7** JDBC contract correctness (analysis-002): the result set now drains/closes
  its stream when `maxRows` is hit so the connection frees without an explicit close;
  `getByte`/`getShort` reject out-of-range values instead of silently narrowing;
  generated-keys rewriting inserts `RETURNING` before a trailing `;` and only rewrites a
  `WITH` statement when it is data-modifying (leaving `WITH ... SELECT` untouched), with the
  column-index overload falling back to `RETURNING *`; the `{fn ...}` escape bugs
  (`dayofmonth`, `locate` reordering, `{fn user}`/`{fn database}`) are fixed and unknown
  `{...}` clauses are rejected; and the stream setters plus the `Blob`/`Clob` length casts
  are bounded (reject > 2GB) and read exactly the declared length. Residual, lower-risk edge
  cases left as-is: a `RETURNING`/DML keyword or terminator hidden inside a string literal
  (naive-regex detection), and `ON CONFLICT` (already valid with end-append).

Exit: the conformance matrix is published; an ORM-backed app boots and runs its
migration + CRUD suite unmodified, direct and through PgBouncer.

### N4 -- Drop-in for pgjdbc

Make migration a non-event.

- [x] **N4.1** Resolved H3: a pluggable `SqlExceptionFactory` seam
  (`PgExceptionFactories` process-wide registry) lets a layer atop the JDBC driver map core
  server errors to its own `SQLException` subtype; `PgSqlExceptions.fromPgException` consults
  the installed factory before the default `java.sql` SQLSTATE mapping. The compat
  `org.postgresql.Driver` installs `PSQLException::from` at class-load, so server errors now
  surface as `org.postgresql.util.PSQLException` carrying a `ServerErrorMessage` (previously
  `PSQLException.from()` was dead code). Unit-tested (`PgSqlExceptionsTest`,
  `SqlExceptionFactoryInstallTest`); full unit suite green.
- [x] **N4.2** `PgDatabaseMetaData.getDriverName()` now returns the pgjdbc-identical
  `"PostgreSQL JDBC Driver"` (was `"pg-java JDBC driver"`), so driver-name-based dialect
  autodetection (Flyway/tooling) and pgjdbc drop-in parity match; `getDatabaseProductName()`
  was already `"PostgreSQL"` (Hibernate's autodetection axis). Unit-tested
  (`PgDatabaseMetaDataTest`, connection-free).
- [ ] **N4.3** The missing vendor-extension ring: `PGConnection`, `PGobject`
  round-trip, geometric types + `PGInterval`, `org.postgresql.ds.PGSimpleDataSource`,
  `CopyManager`, `LargeObjectManager` shims over the native equivalents.
  In progress. Landed: the value classes `org.postgresql.util.PGobject` (base carrier),
  `org.postgresql.geometric.*` (`PGpoint`/`PGlseg`/`PGbox`/`PGpath`/`PGpolygon`/`PGcircle`/`PGline`,
  canonical-text round-trip), `org.postgresql.util.PGInterval` (ISO-8601 + traditional parse, core
  `PgInterval` bridge); and the connection-bound shims `org.postgresql.copy.CopyManager`
  (over core copyIn/copyOut, with a new `PgCopyOutStream.handledRowCount()`),
  `org.postgresql.largeobject.LargeObjectManager` (over the core `lo_*` fastpath, pgjdbc
  READ/WRITE/READWRITE modes), and `org.postgresql.ds.PGSimpleDataSource` (delegate over the native
  DataSource). Value classes and the LO-mode/DataSource-bean surfaces are unit-tested.
  Landed too: the `org.postgresql.PGConnection`/`PGNotification` vendor interfaces and a connection
  wrapper installed in the compat `Driver` -- a dynamic proxy (mirroring the native pooled-connection
  logical handle) that is both a `Connection` and a `PGConnection`, so `unwrap(PGConnection.class)`
  and direct casts work. Wired over the core connection: `getBackendPID`, `getNotifications`,
  `getCopyAPI`, `getLargeObjectAPI`, `createArrayOf` (widening pgjdbc's `Object` arg, boxing
  primitive arrays), `getParameterStatuses`/`getParameterStatus`, and the pure string helpers
  `escapeIdentifier`/`escapeLiteral` (mirroring pgjdbc `Utils`: identifier gets surrounding double
  quotes with internal `"` doubled; literal doubles internal `'` but adds no surrounding quotes and
  never doubles backslashes, since the driver requires `standard_conforming_strings=on`; both reject
  a NUL byte with `22023`). The rest throw (`SQLFeatureNotSupportedException`, or
  `UnsupportedOperationException` where the pgjdbc signature declares no checked exception). Proxy
  wiring, `unwrap`, `createArrayOf` widening, the escaping helpers, and the stub surface are
  unit-tested (`PgConnectionCompatTest`, connection-free).
  Landed since (analysis-011 F8, commit 8ce9b87): `cancelQuery` over the native
  out-of-band cancel -- remove it from any remaining to-do reading of this item.
  Remaining: the throwing stubs (`addDataType`, prepare-threshold, default fetch size),
  the automatic `getObject`->`PGobject` read path, and the COPY/LO/PID functional
  round-trips need a live server -> deferred to docs/follow-up.md (N4.3 section).
- [x] **N4.4** Resolve the layering deviation (Cleaner): core owns/re-exports the
  transaction-status and OID abstractions so jdbc need not `requires` the protocol
  module, restoring the strict `jdbc -> core -> protocol` chain.
  Priority note (analysis-006, F8): treated as an **architecture release
  blocker** -- `pg-java-jdbc/module-info.java` `requires com.jackdb.pgjava.protocol`
  and imported protocol OIDs/status directly, making the protocol surface part of
  JDBC's compile-time contract. RESOLVED in safe steps: (1) `CoreConnection.inTransaction()`
  exposes the `!= IDLE` check as a boolean so `PgResultSet` no longer references
  `protocol.message.TransactionStatus`; (2) a core-owned `com.jackdb.pgjava.core.Oids`
  re-exports every built-in type OID (each constant references its `protocol.Oids`
  counterpart, so values are compiler-verified and cannot drift), and the ~6 jdbc files
  switch their import to it; (3) with no protocol reference left in jdbc source, the
  `requires com.jackdb.pgjava.protocol` is dropped from `pg-java-jdbc/module-info.java`.
  jdbc source now names only core types; protocol stays readable transitively through
  core (which is `requires transitive protocol` because its own API exposes protocol
  types). (unit: `CoreOidsParityTest` pins the re-export against `protocol.Oids`)
- [x] **N4.5** Runtime credential provider: a core `AuthenticationProvider` seam
  (supplies the secret per connection from the chosen mechanism + target host/port/
  user, e.g. an AWS RDS IAM token), wired through `StandardAuthenticator`; the JDBC
  driver loads it from `authenticationPluginClassName`; and the compat layer adapts
  a pgjdbc `org.postgresql.plugin.AuthenticationPlugin` to it, moving that property
  from UNSUPPORTED to supported.
- [x] **N4.6** Define the compat scope explicitly (analysis-002): state in the docs
  whether `pg-java-pgjdbc-compat` is a thin property/driver-name adapter, a migration
  aid, or a true drop-in, and describe it conservatively until N4.1-N4.3 land. The
  "drop-in" claim gates on `PSQLException` + `ServerErrorMessage` parity (N4.1) and the
  vendor-extension ring (N4.3). RESOLVED: the README module description now classifies
  the layer as a **migration aid, not a certified drop-in (yet)** -- naming what is in
  place (exception parity N4.1, driver name N4.2, the value classes and vendor-ring shims)
  and what still gates a true drop-in (stubbed `PGConnection` methods and the live-server
  functional paths tracked in docs/follow-up.md N4.3). The unqualified "drop-in shim"
  wording is removed.
- [ ] **N4.7** pgjdbc-suite exclusion burn-down (analysis-012 A12-M5): the committed
  baseline (`compat-suites/pgjdbc/baselines/REL42.7.13.json`) shows 3821/3865 test cases
  passing with 0 failures and 44 skips -- but **178 pgjdbc test classes never compile**
  against the compat surface (they reference non-shipped `org.postgresql` internals),
  including nearly all the deep behavioral suites: `StatementTest`,
  `PreparedStatementTest`, `ResultSetTest`, `BatchExecuteTest`, `ConnectionTest`,
  `DatabaseMetaDataTest`, `UpdateableResultTest`, `TimestampTest`, `GetObject310Test`,
  `ArrayTest`, `GeneratedKeysTest`. "0 failures" therefore measures only the shallow
  portable subset; **the N4 parity metric is the exclusion count, not the failure
  count**. Work the clusters largest-first (test/jdbc2: 51 classes,
  org/postgresql/jdbc: 22, test/jdbc3: 14, util: 13, test/jdbc4: 11); annotate each
  excluded class as in-scope vs deliberately-deferred (ssl/replication/xa) so the metric
  counts only in-scope classes. Behavior-parity items feeding this: A12-H3 (getObject
  temporal mapping), A12-M14 (Calendar variants), large-object-backed `Blob`/`Clob`
  (A12-M16: pgjdbc's are LO/oid-backed, ours wrap bytea/text in memory -- silently wrong
  data for ported LO apps), multi-result `getMoreResults` (N3.4), statement-scoped
  warnings (A12-LOW), `escapeSyntaxCallMode` (N3.6), and the remaining `PGConnection`
  stubs (N4.3). The compat-suites harness and its regression gate
  (`docs/plans/test-vs-pgjdbc.md`) are the mechanism; refresh the baseline as exclusions
  close so wins are locked in. (it)

Exit: curated pgjdbc sample apps (and a Hibernate dialect) run with only the driver
coordinate changed; every claimed compat behavior is real and tested; the pgjdbc-suite
exclusion count (N4.7) is driven down to the annotated deliberate-deferral floor.

### N5 -- Faster than pgjdbc

Measure first, then optimize, then publish. No vanity numbers.

- [ ] **N5.1** JMH harness with explicit pgjdbc comparisons (C24.1) across all key
  paths, plus a high-concurrency virtual-thread scenario.
  Macro half landed: the `pg-java-bench` module (a driver-agnostic, pgbench-style
  workload benchmark; `docs/plans/jdbc-bench-module.md`) runs the same ~20 workloads
  against pg-java-native, pg-java-pgjdbc-compat, and real pgjdbc, reporting ops/sec,
  latency percentiles, and bytes/op, with a `--virtual-threads` high-concurrency
  scenario. Committed comparison reports are in `docs/benchmarks/` (latest:
  `pgjava-vs-pgjdbc-006.md`; freshest raw run: `scratch/benchmarks-20260708.txt`).
  Current picture (analysis-012 refresh -- the older 002/003 numbers cited here
  previously are stale): native throughput is 99-128% of pgjdbc across the workloads
  (select-rows +28%, single-round-trip paths +2-6%, types/mixed ~parity, batch-insert
  92-94%); read-side allocation is already *lower* than pgjdbc (69-75% bytes/op on
  selects) while write-side allocation is ~2-2.8x pgjdbc (insert/update/types/batch --
  the N5.7 gap, with candidate sites named in analysis-012 section 4d and the
  analysis-010 task list). Remaining for N5.1: the JMH *micro*-benchmark harness for the
  per-call hot paths (zero JMH anywhere in the repo today), and a parity-or-better
  report once N5.7 lands and the batch statement is cached across calls (the N5 exit
  criterion).
- [x] **N5.2** Pipelining / batched extended-protocol messages with error-boundary
  semantics (C11.4), as both a native API and JDBC batch. (analysis-003 P1: JDBC
  `executeBatch` was one full round-trip per row -- the biggest real-world gap vs pgjdbc.)
  RESOLVED: `CoreConnection.executeBatch` parses the statement once and streams Bind/Execute
  in windows terminated by a single Sync (`ceil(N/window)` round-trips), the window bounded by
  both an item count and an 8 MiB byte budget so wide-parameter batches cannot balloon the
  buffer or deadlock; `WireChannel` gained `beginSend`/`append`/`flush` for the buffered writes.
  Each window is an implicit transaction (chunk-atomic): a mid-batch failure rolls back its
  window and a new `PgBatchException` carries the committed prior-window counts, which
  `PgPreparedStatement.executeLargeBatch` maps to `BatchUpdateException`. Measured 44K -> 413K
  ops/sec on default batch-insert against a real server -- ~9.4x, now 84% of pgjdbc
  (`docs/benchmarks/pgjava-vs-pgjdbc-003.md`). (unit: `CoreConnectionBatchTest`; it:
  `JdbcBatchIT` window-spanning / cross-window-failure / wide-row-byte-budget cases.) Follow-ups
  (docs/plans/performance.md): reuse a cached prepared statement across `executeBatch` calls to
  close the remaining ~16% Parse-per-batch gap; the richer native pipelining ergonomics API is
  N6.4; the RETURNING/generated-keys batch stays on the per-row path for now.
- [x] **N5.3** Batch insert rewrite (`reWriteBatchedInserts`-equivalent).
  Status (analysis-006): the opt-in `rewriteBatchUsingArrays` SPI, execution path
  (`PgPreparedStatement.executeArrayBatch`), and `BatchArrayRewriteIT` landed (ADR-0014).
  The one blocking correctness bug -- the rewritten failure path not clearing
  `parameterBatch` (analysis-006 F1) -- is now RESOLVED under N1.12/F1:
  `executeArrayBatch` clears the batch in a `finally`, so a failed rewritten batch is not
  retried (it: `BatchArrayRewriteIT.failedRewrittenBatchIsClearedNotRetried`). With F1
  closed, N5.3 is complete.
- [x] **N5.4** Protocol hot path: both halves landed. The per-frame `byte[]` copy is gone --
  `Frame` is a (buffer,offset,length) view into the reader's shared accumulation buffer
  (c24b4d1; `FrameReaderTest.reusesSharedBufferAcrossFramesForcingCompaction`, `QueryModesIT`
  green vs real PostgreSQL). And `WireChannel.send` no longer materializes via `toByteArray()`:
  it reuses one per-connection `ProtocolEncoder` and drains it zero-copy through
  `PgWriteBuffer.drainTo(Sink)` straight to `transport.write` (d038ea9/bf805d7; `WireChannelTest`,
  `PgWriteBufferTest.drainToHandsBackingBytesWithoutCopy`). The JMH benchmark quantification rides
  with N5.4->N5.1.
- [ ] **N5.5** Binary fast-path throughput (depends on N3.2). (analysis-003 P4: numeric/
  temporal values still decode via text String+parse; flip stable codecs to binary.)
  Progress: the stable scalars (int2/int4/int8/oid/float4/float8/bool/bytea), the fixed-width
  uuid/date/time/timestamp types, and now **numeric** decode the binary form and prefer binary, so
  the named path requests binary for them (`ScalarCodecsTest`, `ResultFormatPolicyTest`). Binary
  numeric reconstructs the base-10000 digit vector into a `BigDecimal` (long accumulator for the
  common <=4-digit case, BigInteger otherwise) at the server's display scale; NaN/Infinity have no
  `BigDecimal` form and throw, matching the text path. **Arrays** also decode binary now: the
  binary array wire form (ndim/hasnull/elemtype header, per-dimension bounds, then row-major
  length-prefixed elements) nests into `List`s, each element decoded in binary by its element codec;
  an array prefers binary exactly when its element type does, so `int4[]`/`numeric[]` go binary while
  `text[]`, `jsonb[]`, and the text-only temporals stay text (`ArrayCodecsTest`). Still text by
  design: timetz/interval (composite forms) and timestamptz (binary UTC offset would differ from the
  session-tz text offset). The binary decoders are complete; what remains for N5.5 is quantifying
  the win via the N5.1 harness.
- [ ] **N5.6** Differential test harness vs libpq/pgjdbc (C24.3).
  Note (analysis-012): the `compat-suites/pgjdbc` harness (pgjdbc's own unmodified test
  suite run against the compat driver, with a committed baseline and regression gate;
  `docs/plans/test-vs-pgjdbc.md`) already delivers much of the differential intent for
  the JDBC surface and is the N4.7 mechanism. N5.6 proper remains the value-level
  libpq/pgjdbc diff harness (identical queries, diff the decoded values/types).
- [ ] **N5.7** Hot-path allocation/copy cleanup (analysis-003 P2/P6-P11; measure with
  N5.1). Already landed (analysis-006): **P2** -- `CodecContext` is now cached on the
  connection (`CoreConnection.codecContext()`, rebuilt only when session state changes)
  rather than allocated per column access; **P5** -- the per-`WireChannel` encoder reuse
  + zero-copy drain landed with N5.4; **P8** -- column-name lookup is a lazily-built exact-case
  + case-insensitive index map cached per result-set metadata (`SimpleRowMetadata.indexOf`,
  analysis-003 P8 / analysis-005 F6), not an O(cols) scan; **P7** -- the JDBC temporal getters
  decode the column once via `getObject`, with the text form a lazy `Supplier` fallback only
  invoked for a non-`java.time` codec value (`PgResultSet`, commit `9dfd9c0`); **P9** -- the
  prepared-statement cache key is memoized on the connection (`CoreConnection.cacheKeyMemoized`), so
  a repeated execute of the same statement (same SQL + parameter-type OIDs + search_path) reuses the
  last key instead of rebuilding the `StringBuilder`/`String` each time; **P6** -- `PgCopyInStream`
  coalesces written chunks into a buffered CopyData batch and flushes once it crosses a 64 KiB
  threshold (or piggybacked on `CopyDone` at `done()`), instead of an encode+flush syscall per
  `write` (`PgCopyInStream.write`/`done`); **P10** -- the bind path reads a codec's first OID via a
  non-cloning `Codec.primaryOid()` (overridden in `AbstractCodec`) instead of cloning the whole OID
  array per parameter in `ParameterEncoder`; **P11** -- `CommandComplete` splits its command tag
  once at construction and reuses the parsed record across every accessor (`command`/`affectedRows`/
  `hasAffectedRows`/`insertOid`), instead of re-splitting per call; the common single-row
  completions (`INSERT 0 1`, `UPDATE 1`, `DELETE 1`, `SELECT 1`) match a shared preallocated `Parsed`
  and skip the split + substring + boxing entirely. All of the enumerated allocation
  wins (P2, P5, P6-P11) have now landed; what remains for N5.7 is quantifying them via the N5.1 JMH
  harness. (The synthetic `DatabaseMetaData` catalog result sets still scan in
  `ResultSets.Metadata.indexOf`, but those are a few columns on a cold path -- a map there would be
  net-negative churn.)

Exit: a committed, reproducible benchmark report shows parity-or-better on every
measured path and a decisive win under high virtual-thread concurrency.

### N6 -- Smarter and easier (beyond pgjdbc)

Where "best ever" lives. Most items ride the existing event SPI, so they are additive
side modules, not core surgery.

- [ ] **N6.1** Observability side modules (C22.2): OpenTelemetry tracing + Micrometer
  metrics over the event SPI. pgjdbc has nothing comparable built in.
- [ ] **N6.2** Resilience (C22.3): failure-injection and protocol-violation/
  resource-exhaustion hardening; polish savepoint-based autosave/retry.
- [ ] **N6.3** Native ergonomics: type-safe row mapping (record/column binding), fluent
  result adapters, best-in-class error UX (surface the full SQLSTATE/detail/hint/
  position already captured).
- [ ] **N6.4** First-class pipelining ergonomics in the native API (async-free,
  virtual-thread driven).
- [ ] **N6.5** Multi-host/failover polish (harden Phase 20 with CI coverage) and richer
  pooler-compatible-mode policing (ADR-0013 open question).
- [ ] **N6.6** Optional JSON adapter side module (ADR open question): codec-agnostic by
  default, with a Jackson/JSON-P binding out-of-core.
- [ ] **N6.7** A small, stable, hard-to-misuse extensibility SPI (analysis-002):
  consolidate the existing hooks -- custom codecs / type lookup, transport/socket
  policy, TLS-material loading, the event SPI (notices/notifications/tracing/metrics),
  the new `AuthenticationProvider` (N4.5), and row mapping above the native core --
  into one documented, versioned surface.

Exit: observability modules published and demoed end-to-end; resilience suite in CI; at
least two "pgjdbc can't do this cleanly" capabilities documented with examples.

### N7 -- 1.0 release

- [ ] **N7.1** Reproducible builds (`project.build.outputTimestamp`), signing, Maven
  Central (C24.8); semver + changelog.
  In progress: the reproducible-build timestamp is set -- `project.build.outputTimestamp`
  (a fixed ISO-8601 value in the parent pom `properties`, bumped per release) makes the
  Maven archiver plugins stamp deterministic entry dates, so rebuilds are byte-stable
  (`mvn -o package` builds all module JARs green with it). Remaining before N7.1 checks off:
  GPG signing, Maven Central (OSSRH) deployment wiring, and the semver policy + changelog.
- [ ] **N7.2** Javadoc, user guide, docs site (C24.6); migration-from-pgjdbc guide.
- [ ] **N7.3** Finalize `module-info` surfaces; lock the public API; expanded fuzzing
  (C24.5).

Exit: signed, reproducible 1.0 artifacts on Maven Central with complete docs and a
stable public API.

### N8 -- Advanced / optional (post-1.0)

Deferred breadth; none on the critical path to "best for mainstream use."

- [ ] **N8.1** Physical + logical replication (C21.1/C21.2).
- [ ] **N8.2** Advanced JDBC (C23.16): scrollable/updatable result sets, deeper
  `XADataSource`/`ConnectionPoolDataSource`, `Array`/`Blob`/`Clob`/`SQLXML`/`Struct`,
  full `CallableStatement`.
  Correctness item pulled forward (analysis-004, F11): `PgXAResource` currently ignores
  the xid -- `start`/`end` do not associate it, `prepare`/`commit`/`rollback` act on
  whatever local transaction is open, and a mismatched or unknown xid is not rejected, so
  a transaction manager can commit/prepare the wrong work with no error. `recover()` also
  omits a `current_database()` filter and every failure maps to `XAER_RMERR` (breaking
  TM recovery of completed xids). Track the xid, reject mismatches with
  `XAER_NOTA`/`XAER_PROTO`, and map "unknown gid" to `XAER_NOTA`. This is a shipped-code
  bug, not just deferred breadth -- prioritize ahead of the rest of N8.2.
  F11 resolved (analysis-004): `PgXAResource` now tracks the started branch by its gid,
  rejects a foreign xid on `start`/`end`/`prepare`/one-phase `commit` with `XAER_NOTA` (a
  second concurrent branch with `XAER_PROTO`) and resets the association on every terminal
  op; `recover()` filters `pg_prepared_xacts` by `current_database()`; and SQLSTATE 42704
  from `COMMIT`/`ROLLBACK PREPARED` maps to `XAER_NOTA` (was always `XAER_RMERR`, which
  looped the TM). The rest of N8.2 (scrollable/updatable RS depth, `CallableStatement`,
  etc.) stays open, so the checkbox remains unchecked. (unit: `PgXAResourceTest` -- xid
  mismatch rejection, second-branch rejection, unknown-gid->NOTA, current_database filter)
- [ ] **N8.3** LOB-style single-large-value streaming (ADR-0005/0008 open question).
- [ ] **N8.4** GSSAPI/Kerberos/SSPI/OAUTHBEARER auth (currently out of scope; revisit
  on demand).

### Sequencing rationale

1. **N1+N2 first, always.** Being "the best" with known bugs and no CI is not credible;
   these cost the least and buy the most trust, and turn the virtual-thread advantage
   from a claim into a verified, benchmarkable fact.
2. **N3 before N4/N5.** Breadth (param binding, binary, metadata) is what lets real apps
   run at all; drop-in compat and speed only matter once the app works.
3. **N5 measure-first.** Commit the benchmark harness early so every later change is
   measured; chase only the optimizations the numbers justify.
4. **N6 is the moat.** Observability, pipelining ergonomics, and resilience are where we
   beat pgjdbc rather than match it, but they are worthless on an unstable base.
5. **N7 gates on N3+N4+N5, not N6.** A compelling 1.0 needs correct + complete +
   compatible + fast; the beyond-pgjdbc differentiators can land across the 1.x line.

---

## Cross-cutting concerns (apply throughout)

- **Encoding:** force UTF8 by default; honor runtime `client_encoding` changes;
  map to a Java `Charset`.
- **Async messages are central:** the executor accepts `NoticeResponse`/
  `ParameterStatus`/`NotificationResponse` at any valid protocol point and never
  treats them as corruption.
- **Secret handling (ADR-0010):** clearable at our boundaries; redact URLs; never
  log secrets; no heap guarantee.
- **Untrusted server input:** pre-read size limits (ADR-0008), default unlimited;
  decoders never crash/over-allocate.
- **Thread-safety:** a connection is single-threaded per logical use; the
  application must not share one concurrently (no built-in pool). A connection may
  be carried by a virtual thread; `ReentrantLock`, never `synchronized` across
  I/O.
- **Streaming, pull-first (ADR-0005):** never buffer a whole result set; adapters
  build on the cursor.
- **Capability gating (ADR-0004):** version-dependent features check capabilities.
- **Pooler awareness (ADR-0013):** features that rely on session state document
  their behavior under transaction pooling.
- **Logging:** SLF4J API only; protocol module log-free.

## Open questions to revisit (track as new ADRs when decided)

1. Single large-value (LOB-style) streaming beyond row streaming (ADR-0005) and
   pre-read size limits (ADR-0008).
2. JSON adapter side module: Jackson vs JSON-P vs codec-agnostic text/bytes.
3. How rich pooler-compatible mode should be (which features to actively police
   vs document).

## Out of scope (for now)

- **Built-in connection pool.** Core ships reset/validate/liveness primitives
  (Phase 15) for external poolers and the JDBC `DataSource`/
  `ConnectionPoolDataSource`; no bespoke pool.
- **Async/reactive API.** Virtual threads make it unnecessary (ADR-0001).
- **GSSAPI/Kerberos, SSPI, OAUTHBEARER authentication** and **GSS transport
  encryption.** Their request messages are decoded so an unsupported mechanism
  fails with a clear error, but no flow is implemented (ADR-0004).

## References (decisions lean on these)

- PostgreSQL protocol: overview, message flow, and message formats (current docs,
  v18 / protocol 3.2, incl. variable-length cancel keys).
- PostgreSQL SASL authentication (SCRAM, channel binding, OAUTHBEARER).
- PostgreSQL libpq connection docs (`sslmode`, `sslnegotiation=direct`,
  `require_auth`, multi-host/Unix-socket URIs, `.pgpass`, service files).
- pgJDBC docs (connection properties, `ssl=true` semantics, prepared-statement
  cache and query-mode knobs).
- Oracle Java 21 virtual threads (pinning and `ReentrantLock` guidance).

## Suggested commit message convention

`<area>: <imperative summary>` where area is one of `protocol`, `core`, `jdbc`,
`build`, `docs`, `test`. Plaintext ASCII, no AI attribution trailers.
