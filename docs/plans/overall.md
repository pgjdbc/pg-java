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
9. **Security by default.** TLS, channel binding, hostname verification, and
   downgrade protection are first-class with safe defaults. See ADR-0009.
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

- **Supported servers:** maintained majors 18/17/16/15/14; optional dev/beta.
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
  ~1 GB) and are not streamed; the codec materializes them. To bound memory the
  connection exposes **optional size limits enforced before the body is read**:
  the incoming length prefix (message length and per-field/`DataRow` length) is
  checked against the cap before any buffer grows, so an oversized value fails
  fast instead of allocating gigabytes.
- **Defaults are unlimited.** Applications expecting hostile/buggy servers, or
  wanting fail-fast on unexpectedly large rows, set a max-message and/or
  max-single-value limit.
- Buffers are reused across messages where clarity allows; big transient
  allocations are released promptly.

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

### ADR-0010: Secret-handling boundary

- Core APIs accept clearable secrets (`char[]`/`byte[]`/`Supplier`), zero
  driver-owned copies after use, and clear outbound auth buffers after flush
  where feasible.
- The JDBC boundary, where `String` passwords arrive via `Properties`/URL,
  converts to a clearable form as early as possible and cannot erase the caller's
  `String`; password-bearing URLs are redacted in logs and `toString`.
- We make no promise that the Java heap never transiently holds a password; we
  minimize lifetime and exposure.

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
- [ ] **C0.6** Build hardening: `maven-enforcer-plugin` (require Java 21, ban
  convergent/duplicate deps), Surefire + Failsafe, integration-test profile. (no
  tests)
- [ ] **C0.7** Dependency license gate: verify ongres SCRAM and slf4j-api are
  PostgreSQL-License-compatible. (no tests)
- [ ] **C0.8** Code style + static analysis: ASCII-safe formatter, `.editorconfig`,
  optional SpotBugs/Error Prone. (no tests)
- [ ] **C0.9** CI workflow: build + unit on push/PR; integration matrix (PG
  18/17/16/15/14 + a PgBouncer job). (no tests)
- [ ] **C0.10** Test-support: Testcontainers base class + reachability smoke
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
  body (default unlimited). (unit)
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
- [x] **C2.13** Golden round-trip tests against ground-truth fixtures (ADR-0003).
  (unit)
- [x] **C2.14** Establish the **wire-compatibility corpus** as a named, structured
  test resource (not scattered one-offs): startup/auth, TLS negotiation, simple
  query, extended query, COPY, error, malformed-length, and both protocol 3.0 and
  3.2 fixtures (plus PgBouncer/proxy captures where feasible). Subsequent phases
  add to this corpus rather than inventing local fixtures. (unit)

## Phase 3 -- Sans-I/O codec facade (pg-java-protocol)

- [ ] **C3.1** `ProtocolDecoder`: bytes -> typed backend messages, phase-aware.
  (unit)
- [ ] **C3.2** `ProtocolEncoder`: typed frontend messages -> bytes. (unit)
- [ ] **C3.3** Property/fuzz tests: malformed input never crashes or
  over-allocates. (unit)
- [ ] **C3.4** `module-info.java` for `pg-java-protocol`; verify dependency-free.
  (unit)

## Phase 4 -- Core foundations, no I/O (pg-java-core)

- [ ] **C4.1** Public native API skeleton (ADR-0006): connection/client type,
  config entry, `PgResultStream`/`Row`, result summary, as interfaces. (unit)
- [ ] **C4.2** Exception and warning model (ADR-0007). (unit)
- [ ] **C4.3** Event/listener SPI with no-op default (lifecycle, notices,
  notifications), wired from the start. (unit)
- [ ] **C4.4** Capability/compatibility model (ADR-0004): capabilities from a
  server version + protocol-version policy. (unit)
- [ ] **C4.5** Buffer/memory management (ADR-0008): reusable buffers, optional
  pre-read message/value limits (default unlimited). (unit)
- [ ] **C4.6** Secret-handling utilities (ADR-0010): clearable holders,
  redaction. (unit)

## Phase 5 -- Transport and configuration (pg-java-core)

- [ ] **C5.1** Configuration model: hosts/ports, database, user, clearable
  password (`char[]`/supplier), runtime params, timeouts (connect/login/socket/
  query/cancel), SSL settings, application_name, options. Immutable + builder;
  secrets redacted in `toString`. (unit)
- [ ] **C5.2** Connection string parsing: `postgresql://` URIs and key-value,
  multi-host host/port matching, IPv6 host parsing, `hostaddr`, `PG*` env vars,
  percent-decoding, precedence. **Multi-host syntax parses, but connecting with
  more than one host is rejected with a clear "not yet supported" error until
  Phase 20** (likewise `target_session_attrs`/load-balancing semantics), so users
  are never silently given behavior the connector does not yet honor. (unit)
- [ ] **C5.3** `.pgpass`/passfile and `pg_service.conf` resolution. (unit)
- [ ] **C5.4** `Transport` interface + in-memory `ScriptedTransport`. (unit)
- [ ] **C5.5** Programmable mock PostgreSQL server (test-only, ADR-0003). (unit)
- [ ] **C5.6** Blocking socket transport (`java.net.Socket`): connect timeout,
  TCP options, `ReentrantLock`-guarded I/O (no pinning). (it)
- [ ] **C5.7** Unix-domain socket transport (Java 21 `UnixDomainSocketAddress` /
  `SocketChannel`); empty/absolute-path host means a local socket. (it)

## Phase 6 -- Startup, trust auth, and the walking skeleton (pg-java-core)

Earliest end-to-end path, over plaintext, before TLS/SCRAM.

- [ ] **C6.1** Startup orchestration: send `StartupMessage` at the configured
  protocol version (**default 3.0**; `latest`/`3.2` opt-in handle
  `NegotiateProtocolVersion` fallback, ADR-0004), dispatch auth requests,
  accumulate `ParameterStatus` + `BackendKeyData` (variable-length) until
  `ReadyForQuery`; FATAL `ErrorResponse` maps to auth/connection exceptions.
  Record the negotiated protocol version for later cancellation. Tested via
  `ScriptedTransport`/mock server. (unit)
- [ ] **C6.2** Trust / `AuthenticationOk` end-to-end over the blocking transport.
  (it)
- [ ] **C6.3** Minimal pull-cursor simple-query executor: send `Query`, drive a
  `PgResultStream` over the message stream to `ReadyForQuery`, exposing text/raw
  column values; multi-statement; clean close/drain. **Milestone M1: SELECT 1
  works.** (unit + it)

## Phase 7 -- TLS / transport security (pg-java-core)

- [ ] **C7.1** `SSLRequest` negotiation + socket upgrade via `SSLContext`; fail
  closed on rejection when required; prefer/allow reconnect dance. (it)
- [ ] **C7.2** `sslmode` spectrum + `ssl=true` = verify cert+hostname (ADR-0009);
  negative cases as tests (hostname mismatch, expired/untrusted cert). (it)
- [ ] **C7.3** Trust material: system store vs CA file, mutual TLS, CRL, SNI, TLS
  min/max version, custom `SSLContext`/`SSLSocketFactory`. (unit + it)
- [ ] **C7.4** Direct TLS (`sslnegotiation=direct`, PG17+), gated to require+.
  (it)
- [ ] **C7.5** Capture `tls-server-end-point` channel-binding data. (unit + it)

## Phase 8 -- Authentication completion (pg-java-core)

- [ ] **C8.1** Cleartext password auth; password as `char[]`, zeroed after the
  `PasswordMessage`. (unit + it)
- [ ] **C8.2** MD5 password auth (known vectors); clear intermediates; honor
  `require_auth` refusal of MD5. (unit + it)
- [ ] **C8.3** SASL `SCRAM-SHA-256` via ongres; clear password/intermediates.
  (it)
- [ ] **C8.4** `SCRAM-SHA-256-PLUS` channel binding; `channelBinding`
  disable/prefer/require policy with downgrade protection. (it)
- [ ] **C8.5** `require_auth` policy enforcement and a clear "unsupported
  authentication mechanism" error for out-of-scope mechanisms (GSS/SSPI/OAuth).
  (unit + it)
- [ ] **C8.6** Post-auth bootstrap: capabilities from `server_version`, force
  UTF8/ISO defaults (ADR-0011), charset, integer_datetimes, TimeZone. (unit + it)

## Phase 9 -- Pull-stream result API and simple-query completion (pg-java-core)

- [ ] **C9.1** Finalize `PgResultStream`/`Row` semantics: current-row lifetime,
  connection-busy rules, early termination, close/drain. (unit + it)
- [ ] **C9.2** Make async-message handling central to the executor:
  `NoticeResponse`/`ParameterStatus`/`NotificationResponse` accepted at any valid
  point; route via the event SPI; **apply** runtime `ParameterStatus` changes
  (client_encoding/TimeZone/DateStyle/standard_conforming_strings) to live state.
  (unit + it)
- [ ] **C9.3** Error handling and aborted-transaction state; drain to
  `ReadyForQuery`; mark broken vs reusable. (unit + it)
- [ ] **C9.4** Adapters on the cursor: `forEach`/`RowConsumer`, `map`, `collect`,
  exactly-one/at-most-one, count. (unit + it)
- [ ] **C9.5** API-review checkpoint (ADR-0006). (no tests)

## Phase 10 -- Type system and value codecs (pg-java-core)

Strategy per ADR-0011; tested through the Phase 6/9 executor. Sliced so a usable
driver exists after the first few items; later slices are post-MVP.

- [ ] **C10.1** Codec SPI + registry; built-in OIDs global, user OIDs
  per-connection/per-database; format negotiation; conservative binary policy.
  (unit)
- [ ] **C10.2** Text/raw fallback codec + `Row` typed-getter integration: every
  type is at least accessible as text/bytes, so the driver is usable before any
  specific codec exists. [MVP] (unit + it)
- [ ] **C10.3** Unknown-parameter/null typing and `setString` policy (varchar vs
  unspecified). [MVP] (unit + it)
- [ ] **C10.4** Core JDBC primitive codecs: bool, int2/4/8, float4/8 (NaN/Inf),
  numeric (BigDecimal; NaN, Inf on PG14+), text family, bytea; typmod handling.
  [MVP] (unit + it)
- [ ] **C10.5** Temporal codecs (binary-preferred): date/time/timetz/timestamp/
  timestamptz/interval; +/-infinity; BC/large years. [MVP] (unit + it)
- [ ] **C10.6** uuid, json/jsonb (as text by default), inet/cidr/macaddr/
  macaddr8. [MVP] (unit + it)
- [ ] **C10.7** Remaining scalars: xml, money, bit/varbit. (post-MVP) (unit + it)
- [ ] **C10.8** Arrays (incl. enum/composite/domain arrays, null elements, lower
  bounds, multi-dim). (post-MVP) (epic) (unit + it)
- [ ] **C10.9** Per-database type cache (enums/domains/composites) with
  invalidation on DDL/`search_path` change. (post-MVP) (epic) (unit + it)
- [ ] **C10.10** Range and multirange (gated PG14+). (post-MVP) (unit + it)
- [ ] **C10.11** User-codec extension point for application-supplied types.
  (post-MVP) (unit + it)

## Phase 11 -- Extended query protocol (pg-java-core)

- [ ] **C11.1** Parameterized query via unnamed statement/portal fast path;
  parameter encoding/typing; reuse the pull cursor; query-mode knob (ADR-0012).
  (unit + it)
- [ ] **C11.2** Portals + fetch size: bounded `Execute` + `PortalSuspended`
  resumption, under the same cursor. (unit + it)
- [ ] **C11.3** Result format policy (binary vs text per type/column). (unit + it)
- [ ] **C11.4** Pipelining / batched extended messages with error-boundary
  semantics. (epic) (unit + it)
- [ ] **C11.5** API-review checkpoint (ADR-0006). (no tests)

## Phase 12 -- Prepared statements and cache (pg-java-core)

- [ ] **C12.1** Prepared statement objects (named); Describe for param/result
  metadata; reuse. (unit + it)
- [ ] **C12.2** prepareThreshold + cache (search_path-sensitive key, memory
  budget, disable mode, unnamed path); transparent re-prepare on 0A000. (epic)
  (unit + it)

## Phase 13 -- Transactions and session state (pg-java-core)

- [ ] **C13.1** Transaction control: autocommit semantics (when to send `BEGIN`),
  implicit transactions in multi-statement simple queries, commit/rollback,
  status from `ReadyForQuery`. (unit + it)
- [ ] **C13.2** Failed-transaction state: reject most commands until rollback;
  optional savepoint-based autosave/retry mode (for cached-plan failures). (unit
  + it)
- [ ] **C13.3** Savepoints; isolation level and read-only timing
  (`BEGIN ...` vs `SET SESSION CHARACTERISTICS`); search_path/application_name.
  (unit + it)

## Phase 14 -- Cancellation and timeouts (pg-java-core)

- [ ] **C14.1** Out-of-band cancellation, **keyed to the negotiated protocol**:
  3.0 sends a fixed 4-byte secret, 3.2 sends the variable-length secret, and an
  opaque middleware key is sent as preserved raw bytes (never reinterpreted). A
  side connection sends `CancelRequest` and gets no reply; the driver continues
  reading the original connection to learn the outcome (which remains
  authoritative even if the cancel connection fails), and handles the race where
  the cancel arrives after the query already completed. Cancel connect/socket
  timeouts. (it)
- [ ] **C14.2** Client query/statement timeout (distinct from server
  `statement_timeout`); socket read timeouts; clean post-cancel recovery. (unit +
  it)

## Phase 15 -- Resource lifecycle (pg-java-core)

- [ ] **C15.1** Close semantics: `close()` while a query/result stream is active;
  socket EOF mid-message; mark connection broken vs reusable. (unit + it)
- [ ] **C15.2** Cleanup after failed auth/startup and after a protocol violation;
  leak detection policy; warning chain. (unit + it)
- [ ] **C15.3** Connection reset/validate for external pools: `RESET ALL`,
  `DISCARD ALL` (rollback first; clears the prepared-statement cache), `SELECT 1`
  liveness, graceful `Terminate`. No built-in pool. (unit + it)

## Phase 16 -- Pooler and proxy compatibility (pg-java-core)

- [ ] **C16.1** Pooler-compatible mode (ADR-0013): unnamed-only/simple-query
  modes, disable named-statement cache, document unavailable features under
  transaction pooling; PgBouncer tests where feasible. (epic) (it)

## Phase 17 -- COPY (pg-java-core)

- [ ] **C17.1** COPY OUT stream (respect value-size limits). (unit + it)
- [ ] **C17.2** COPY IN stream (`CopyDone`/`CopyFail`). (unit + it)
- [ ] **C17.3** COPY format helpers (text/CSV/binary). Deferrable. (unit + it)

## Phase 18 -- LISTEN / NOTIFY (pg-java-core)

- [ ] **C18.1** Notification ownership design: polling delivery as baseline;
  background delivery only on a connection the app dedicates to listening, via a
  virtual-thread reader, with the single-threaded-per-use conflict spelled out;
  deliver via the event SPI. (epic) (unit + it)

## Phase 19 -- Large objects (pg-java-core, deferrable)

- [ ] **C19.1** `lo_*` fastpath API. (unit + it)

## Phase 20 -- Multi-host and failover (pg-java-core)

- [ ] **C20.1** Multi-host connect, `targetServerType` (primary/secondary/any),
  load balancing, failover on connect. (it)

## Phase 21 -- Replication (pg-java-core, advanced/optional)

- [ ] **C21.1** Physical replication (`START_REPLICATION`, CopyBoth, keepalives).
  (it)
- [ ] **C21.2** Logical replication / decoding stream. (it)

## Phase 22 -- Observability, resilience, core modularization (pg-java-core)

- [ ] **C22.1** SLF4J-API logging across connect/auth/query/error; secrets never
  logged; URLs redacted. (unit)
- [ ] **C22.2** Tracing/metrics adapters over the event SPI (optional side
  modules). (unit)
- [ ] **C22.3** Failure-injection/resilience tests; protocol-violation and
  resource-exhaustion hardening. (unit + it)
- [ ] **C22.4** `module-info.java` for `pg-java-core`. (unit)

## Phase 23 -- JDBC layer (pg-java-jdbc)

Lean first, breadth later. M5 = the walking skeleton (through C23.8); M6 adds
production features; advanced items are explicitly later.

- [ ] **C23.1** Create the module; register in parent; depend on core. (no tests)
- [ ] **C23.2** **SQL rewrite/parse layer** (before PreparedStatement): a real
  lexer handling single-quoted/escaped strings, double-quoted identifiers, line/
  block comments, dollar-quoted strings, `?` -> `$n` (skipping `?` in literals/
  comments/operators), casts like `?::uuid`, and JDBC escape syntax
  (`{fn ...}`, `{call ...}`, date/time literals, outer joins). (epic) (unit)
- [ ] **C23.3** `java.sql.Driver` + auto-registration, `acceptsURL`,
  `getPropertyInfo`, URL/property -> core config (secret boundary, ADR-0010).
  (unit + it)
- [ ] **C23.4** `Connection`: autocommit, isolation, read-only, close, isValid,
  warnings, unwrap. (unit + it)
- [ ] **C23.5** Simple `DataSource` (returns plain connections; no pool): JDBC
  users expect a `DataSource` early, often before advanced metadata.
  `ConnectionPoolDataSource`/`XADataSource` stay later (C23.16). [MVP] (unit + it)
- [ ] **C23.6** `Statement`: execute/Query/Update/LargeUpdate, multiple results,
  update counts, fetch size, max rows, escape processing. (unit + it)
- [ ] **C23.7** Forward-only `ResultSet` + `ResultSetMetaData`: getXxx, wasNull,
  conversions, single-value streams (`getBinaryStream`/`getCharacterStream`).
  (unit + it)
- [ ] **C23.8** `PreparedStatement` (uses C23.2) + `ParameterMetaData`. **M5.**
  (unit + it)
- [ ] **C23.9** JDBC <-> core type mapping (`getObject`/`setObject`,
  `java.sql.Types`, java.time + legacy date/time, calendars). (unit + it)
- [ ] **C23.10** `SQLException` mapping from `PgException` SQLSTATE classes;
  warnings. (unit + it)
- [ ] **C23.11** Generated keys (`RETURNING`), holdability, JDBC savepoints. (unit
  + it)
- [ ] **C23.12** `DatabaseMetaData` basics (identifiers, capabilities, type
  info). (unit + it)
- [ ] **C23.13** Batch execution (non-pipelined acceptable initially; pipelined
  once C11.4 lands). (unit + it)
- [ ] **C23.14** `module-info.java` (requires `java.sql`). (unit)
- [ ] **C23.15** JDBC compliance / conformance suite **with a triage matrix**
  classifying every feature as: fully supported / supported-with-limitation /
  deliberately unsupported / deferred / not-applicable-to-PostgreSQL. Cover at
  least `CallableStatement`, scrollable/updatable result sets, `Blob`/`Clob`/
  `SQLXML`/`Array`, holdability, generated keys, and escape processing. (it)
- [ ] **C23.16** Advanced (deferred): `CallableStatement`, full
  `DatabaseMetaData` catalog queries, scrollable/updatable result sets,
  `XADataSource`, `ConnectionPoolDataSource`, `Array`/`Blob`/`Clob`/`SQLXML`/
  `Struct`. (epic) (unit + it)

## Phase 24 -- Quality, packaging, release

- [ ] **C24.1** JMH benchmarks with **explicit target comparisons vs pgjdbc**
  (so they are not vanity numbers): connect latency, simple-query latency,
  extended-query latency, repeated prepared-statement execution, fetch-size
  behavior, decode throughput for common types, memory use for large result
  sets, and COPY throughput. (no tests)
- [ ] **C24.2** Virtual-thread pinning test under load. (it)
- [ ] **C24.3** Differential test harness vs libpq/pgjdbc. (it)
- [ ] **C24.4** Coverage gates (JaCoCo). (no tests)
- [ ] **C24.5** Expanded fuzzing. (unit)
- [ ] **C24.6** Javadoc, user guide, docs site. (no tests)
- [ ] **C24.7** PostgreSQL version matrix + PgBouncer job in CI. (it)
- [ ] **C24.8** Release engineering: semver, changelog, signing, Maven Central,
  reproducible builds. (no tests)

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
