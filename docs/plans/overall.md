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

1. **PostgreSQL-first.** Model the real wire protocol and server semantics. Do
   not contort the core API to fit JDBC. The native API is the product; JDBC is a
   layer on top.
2. **Sans-I/O codecs (not a sans-I/O state machine).** Message framing and
   encode/decode are pure and operate on in-memory buffers; they never touch a
   socket and are unit-testable without a server. Connection *orchestration* (the
   auth handshake, query lifecycle, extended-protocol sequencing) is ordinary
   blocking code in core, driven by a `Transport`. No async API is planned
   (virtual threads make it unnecessary); see ADR-0001.
3. **Strict layering.** `pg-java-jdbc` -> `pg-java-core` -> `pg-java-protocol`.
   No reverse or cyclic dependencies. JDBC types (`java.sql.*`) never leak below
   the JDBC module.
4. **Minimal dependencies.** `pg-java-protocol` stays dependency-free.
   `pg-java-core` takes only carefully chosen runtime deps (SCRAM, and SLF4J as
   the logging API). Everything else is test/build scope. Dependency licenses
   must be compatible with the PostgreSQL License (verified in Phase 0).
5. **Streaming-first results.** The fundamental query primitive delivers rows one
   at a time to a caller-supplied consumer as they are read off the wire; the
   full result set is never buffered in memory by the driver. This holds for
   every query regardless of protocol (simple or extended) or whether a portal is
   used. All aggregate conveniences (collect to a list, fetch one row, etc.) are
   thin helpers built on top of the streaming primitive. See ADR-0005.
6. **Secrets are clearable and never logged.** Passwords and all authentication
   material are held in `char[]`/`byte[]` (or suppliers) so they can be zeroed
   after use, never `String`. Nothing in the driver ever logs a password, key, or
   auth token, at any log level.
7. **Server bytes are untrusted.** A malicious or buggy server can send crafted
   or malformed messages. Every length read from the wire is bounded; decoders
   never crash or over-allocate; the protocol layer is fuzzed.
8. **Fidelity in errors.** Surface full PostgreSQL error/notice fields
   (SQLSTATE, severity, message, detail, hint, position, schema/table/column,
   constraint, file/line/routine).
9. **Security by default.** TLS and channel binding supported, safe SSL defaults,
   downgrade protection (`channel_binding=require`).
10. **Plaintext ASCII only** in all source, docs, comments, and commit messages.

## Architectural decisions (decide early, record as ADRs)

These are written up as ADR commits in Phase 0 so the rationale is durable.

### ADR-0001: I/O and concurrency model (the big one)

**Decision: codecs-only sans-I/O + a pluggable blocking transport, no Netty.
Baseline Java 21 makes virtual threads a first-class part of this choice.**

Targeting Java 21+ is what makes the opinionated I/O choice clean rather than a
compromise: virtual threads (stable since Java 21) let simple, blocking-style
code scale to large connection counts without an event loop, so we get the
simplicity of blocking I/O and most of the scalability usually associated with
async.

What "sans-I/O" means here, precisely (this resolves a real ambiguity):

- The **codecs** are sans-I/O: framing and message encode/decode are pure
  functions over byte buffers, in `pg-java-protocol`. They are fully unit-
  testable with no socket.
- The **orchestration** (auth handshake, query lifecycle, extended-protocol
  message ordering) is ordinary blocking read-message/write-message code in
  `pg-java-core`, sitting on a `Transport`. It is **not** a pure state machine.
- **No async/reactive API is planned.** Virtual threads make blocking-style code
  scale to the connection counts that historically motivated reactive drivers, so
  a separate non-blocking API would only add a second code path to maintain for
  no real benefit. We are not building one. (If a Reactive-Streams-style
  backpressure surface is ever wanted, it can sit on virtual threads too.)
- Consequence, stated honestly: because there is no async API, the orchestration
  is free to be straightforward blocking code. Were async ever reconsidered, the
  blocking orchestration would need an async-capable rewrite; only the byte-level
  codecs would carry over unchanged. The design still keeps orchestration
  testable without real sockets via a scripted/mock transport. We are explicitly
  **not** building a full sans-I/O protocol state machine (the h11/hyper style):
  it imposes an awkward internal API and is the project's biggest design risk for
  a blocking-first driver.

Reasoning over the I/O options:

- **Blocking I/O (`java.net.Socket`) on virtual threads.** Simplest to get
  correct; one logical connection maps to blocking read/write calls. On Java 21+
  these run on virtual threads, so thread cost is not the scaling limit. Chosen
  as the first and long-term default transport.
- **Java NIO event loop.** Significantly more complex; its main historical
  justification (scaling without thread-per-connection) is largely removed by
  virtual threads. Deferred.
- **Netty.** Large, opinionated dependency that would couple the core to its
  buffer and threading model. Virtual threads remove the need. **No Netty.**

**Scaling honesty:** virtual threads remove *thread* cost, not *per-connection
memory*. Each live connection still holds a socket plus read/write buffers, so
hundreds of thousands of connections implies a real buffer-memory budget (see
ADR-0008). The scaling claim is "threads are not the bottleneck," not "memory is
free."

**Virtual-thread discipline (required throughout):** never hold a `synchronized`
monitor across a blocking I/O call; use `ReentrantLock` instead, so virtual
threads are never pinned to carrier threads. Avoid thread-locals for per-call
state on hot paths. A CI test asserts non-pinning under load (see ADR-0003).

### ADR-0002: Module boundaries and dependency policy

- `pg-java-protocol`: pure wire codecs + framing. **No orchestration, no I/O, no
  JDBC, zero runtime dependencies.**
- `pg-java-core`: transport, connection orchestration, authentication, type
  system, executor, public native API, connection lifecycle (no built-in pool).
  Runtime deps limited to SCRAM
  (ongres) and the SLF4J API. May use `java.net`, `javax.net.ssl`, `java.time`.
- `pg-java-jdbc`: `java.sql.*` implemented on `pg-java-core`.
- Logging via the **SLF4J API** (`slf4j-api` only; no bundled binding). The
  protocol module stays log-free.
- **Modularity is validated as we build, not retrofitted at the end.** Each
  module gets a JPMS `module-info.java` as soon as its public surface stabilizes
  (protocol after Phase 3, core before the JDBC module, jdbc in its own phase) to
  avoid late split-package / automatic-module / reflective-access surprises.

### ADR-0003: Testing strategy

- Unit tests (JUnit 5) live in each module; protocol and orchestration tests use
  in-memory transports and captured byte vectors ("golden" fixtures).
- **Golden fixtures are captured from ground truth** (libpq / Wireshark / psql),
  not hand-derived from the same reasoning that wrote the encoder, and committed
  as test resources. Otherwise the encoder is only tested against itself.
- A **programmable mock PostgreSQL server** (test-only) speaks the wire protocol
  so we can drive auth edge cases, `NegotiateProtocolVersion`, protocol
  violations, and server-closes-mid-query that a real server will not reliably
  produce.
- Integration tests use Testcontainers + a PostgreSQL image, run via the Failsafe
  plugin in a dedicated profile so a normal `mvn test` does not require Docker.
- **Negative TLS matrix** is first-class: `verify-full` must reject hostname
  mismatch, expired/untrusted certs must fail closed, `channel_binding=require`
  must refuse a downgrade.
- **Differential testing**: run identical queries through libpq/pgjdbc and
  pg-java and diff values and types.
- A **version matrix** (recent supported PostgreSQL majors) runs the integration
  suite in CI.
- Protocol decoders get fuzz/property tests; a load test asserts no virtual-
  thread pinning (`-Djdk.tracePinnedThreads`).

### ADR-0004: Supported surface, baselines, and capability gating

- Build/runtime baseline Java 21. Virtual threads per ADR-0001.
- Wire protocol 3.0, with `NegotiateProtocolVersion` handling so newer servers
  that offer 3.x can be talked to safely. Forward-compat note: protocol 3.2 adds
  variable-length cancel keys and `_pq_` parameter negotiation; the model is kept
  open to it.
- Assume `integer_datetimes` (always true on modern servers); detect and reject
  otherwise.
- **Capability gating.** Many features are server-version dependent: SCRAM
  (PG10+), multirange and numeric `Infinity` (PG14+), the `MERGE` command tag
  (PG15+), and more. The post-auth bootstrap derives a capability set from
  `server_version` (and `ParameterStatus`), and codecs/features query it rather
  than assuming. Built-in type OIDs are stable and global; **user-defined type
  OIDs are per-database** and must never be cached globally.
- Supported server versions: recent maintained PostgreSQL majors (pinned in the
  CI matrix, revisited per release).
- GSSAPI/Kerberos authentication and GSS transport encryption are **out of scope
  for now** (see "Out of scope"). The protocol model still decodes related
  backend messages so an unexpected GSS request is reported cleanly.

### ADR-0005: Streaming row-consumer query model

**Decision: the lowest-level query primitive streams rows to a caller-supplied
consumer; everything else is built on top.**

- The core executor exposes something like
  `execute(sql, params, RowConsumer)` (plus a parameterless simple-query form).
  As each `DataRow` is read off the wire it is decoded into a row view and passed
  to the consumer before the next message is read. The driver never accumulates
  the whole result set.
- The consumer can request early termination. The executor then stops delivering
  rows and performs whatever protocol cleanup is required (drain to
  `ReadyForQuery` for a simple query; `Close` the portal and `Sync` for the
  extended protocol) so the connection is left in a clean, reusable state.
- This is **protocol- and portal-agnostic**: a plain simple-protocol `SELECT`
  streams row-by-row just like an extended-protocol portal does. Server-side
  fetch sizing via portals is a memory optimization on the server side; it is not
  required for client-side streaming to work.
- The row view handed to the consumer is only guaranteed valid for the duration
  of that callback (it may reuse backing buffers); consumers that need to retain
  data copy it out. Aggregate helpers handle this copying for the caller.
- **Aggregate/convenience helpers are thin wrappers** over the streaming
  primitive: collect to `List`, fetch exactly-one / at-most-one, map each row,
  count, `forEach`, etc. They must not introduce a second, separate read path.
- **Scope boundary (large rows vs large result sets).** This model solves large
  result sets (many rows). It does *not* by itself solve a single enormous value
  (one row, one multi-hundred-MB column): a codec still materializes that value.
  Streaming a single large value (LOB-style) is tracked as an open question, not
  delivered by ADR-0005.

### ADR-0006: Public native API design

**Decision: design the native API as a deliberate unit before the executor is
built, not by accretion.** The native API is what users actually program against
and is the whole point of being "PostgreSQL-first."

- Define the core surface up front as interfaces with no implementation: the
  connection/client type, the configuration entry point and builder, the
  streaming `Row` / `RowConsumer`, the result summary, and the exception tree.
- Names read naturally for PostgreSQL users and do not mirror JDBC.
- Blocking signatures (methods return values directly). No async API is planned
  (ADR-0001), so signatures are not contorted to anticipate one.
- A short API-review checkpoint happens after the extended protocol lands
  (end of Phase 10), before the surface is widely depended upon.

### ADR-0007: Exception and warning model

**Decision: the native API throws unchecked exceptions; warnings/notices are a
separate non-fatal channel.** Defined early because auth and TLS failures need it
before the executor exists.

- `PgException` (unchecked) is the root, carrying the full PostgreSQL error
  fields (ADR-0004 fidelity). Subtypes are derived from the SQLSTATE class
  (connection, integrity-constraint, syntax, transaction-rollback/serialization,
  insufficient-resources, etc.) so callers can branch without string matching.
- Connection/config/TLS/auth failures map to dedicated subtypes.
- `NoticeResponse` and `SQLWarning`-equivalent messages are delivered via the
  event/listener SPI and/or accessible on the connection; they never throw.
- The JDBC layer maps `PgException` to the appropriate `SQLException` subtype.

### ADR-0008: Buffer and memory management

**Decision: heap-backed reusable buffers; size limits default to unlimited and
are enforced before any oversized payload is read.**

- Per-connection read/write buffers are heap `byte[]`/`ByteBuffer` (not direct),
  to avoid native-memory blowup across very many virtual-thread-backed
  connections. Initial size and growth are bounded and configurable.
- **Large single values are unavoidable** (a PostgreSQL value/field length is an
  int32 and can be near 1 GB). We do not try to stream a single value; the codec
  materializes it. To bound memory, the connection exposes **configurable size
  limits that are enforced before the data is read**: the incoming length prefix
  (message length, and per-field/`DataRow` length) is checked against the cap
  *before* the body is read or any buffer is grown, so an oversized value fails
  fast with a clear error rather than allocating gigabytes.
- **Defaults are unlimited** (no cap), preserving the ability to read arbitrarily
  large values out of the box. An application can set a fixed maximum (e.g. a max
  message size and/or a max single-value size) to prevent unbounded allocation
  from a hostile or buggy server, or simply to fail fast on unexpectedly large
  rows.
- Buffers are reused across messages where it does not compromise clarity; large
  transient allocations (one big value) are released promptly.

Single large-value *streaming* (handing a multi-hundred-MB column to a consumer
incrementally rather than materializing it) remains an open question; it is
distinct from the pre-read size limits above, which only decide whether to read
the value at all.

## Milestones

- **M1 Walking skeleton:** connect (trust auth, then TLS+SCRAM) and run
  `SELECT 1` via the simple query protocol, streaming the row as text. (through
  Phase 8)
- **M2 Typed and parameterized:** the type system plus the extended protocol;
  typed values and `SELECT $1`-style parameters. (through Phase 10)
- **M3 Statements, transactions, cancellation:** prepared statements + cache,
  transactions/savepoints, query cancellation and timeouts. (through Phase 12)
- **M4 Full PostgreSQL features:** COPY, LISTEN/NOTIFY, large objects,
  connection lifecycle, multi-host. (through Phase 17)
- **M5 JDBC:** a usable JDBC driver atop core. (through Phase 20)
- **M6 Production hardening:** benchmarks, modularization, docs, release, version
  and differential matrices. (Phase 21)

---

## Phase 0 -- Foundations and decisions

- [x] **C0.1** Scaffold parent + `pg-java-protocol` + `pg-java-core` Maven
  modules with placeholder `package-info.java`. (no tests) [DONE]
- [ ] **C0.2** Add this plan (`docs/plans/overall.md`). (no tests)
- [ ] **C0.3** ADR-0001: I/O and concurrency model. (no tests)
- [ ] **C0.4** ADR-0002: module boundaries and dependency policy. (no tests)
- [ ] **C0.5** ADR-0003: testing strategy. (no tests)
- [ ] **C0.6** ADR-0004: supported surface, baselines, capability gating. (no
  tests)
- [ ] **C0.7** ADR-0005: streaming row-consumer model. (no tests)
- [ ] **C0.8** ADR-0006: public native API design. (no tests)
- [ ] **C0.9** ADR-0007: exception and warning model. (no tests)
- [ ] **C0.10** ADR-0008: buffer and memory management. (no tests)
- [ ] **C0.11** Build hardening: `maven-enforcer-plugin` (require Java 21, ban
  duplicate/convergent deps), configure Surefire and Failsafe, set up the
  integration-test profile. (no tests)
- [ ] **C0.12** Dependency license gate: verify ongres SCRAM and slf4j-api are
  compatible with the PostgreSQL License; document and enforce. (no tests)
- [ ] **C0.13** Code style + static analysis: formatter config (ASCII-safe),
  `.editorconfig`, optional SpotBugs/Error Prone wiring. (no tests)
- [ ] **C0.14** CI workflow (GitHub Actions): build + unit tests on push/PR;
  separate job for the integration matrix. (no tests)
- [ ] **C0.15** Test-support: Testcontainers-based `PostgresIntegrationTest` base
  class; a smoke test that starts a container and asserts it is reachable (no
  driver yet). (it)

## Phase 1 -- Protocol primitives (pg-java-protocol)

- [ ] **C1.1** Buffer utilities: growable big-endian write buffer and a read
  cursor over `ByteBuffer`/`byte[]`; helpers for int8/16/32, C-strings,
  length-prefixed bodies, byte slices. Buffer sizing/caps per ADR-0008. (unit)
- [ ] **C1.2** Protocol constants: version codes (3.0 = 196608, SSL/GSS request
  codes), frontend/backend message type bytes, auth request subtypes,
  transaction-status indicators, format codes, and an initial well-known OID
  catalog. (unit)
- [ ] **C1.3** Frame reader (sans-I/O incremental decoder): accumulate bytes,
  emit `(type, payload-slice)` frames, handle partial/fragmented input and the
  startup-phase messages that have no type byte. Check the message length prefix
  against the configurable max-message-size limit (ADR-0008) **before** reading
  the body or growing any buffer; default unlimited. (unit)
- [ ] **C1.4** Frame writer: emit typed messages (type + length + body) and the
  untyped startup-phase messages. (unit)

## Phase 2 -- Message model and codecs (pg-java-protocol)

Backend messages first (we must read them), then frontend.

- [ ] **C2.1** Backend `ErrorResponse`/`NoticeResponse` with full field parsing
  (severity, SQLSTATE, message, detail, hint, position, internal position/query,
  where, schema/table/column/datatype/constraint, file/line/routine). (unit)
- [ ] **C2.2** Backend authentication family decode: Ok, KerberosV5,
  CleartextPassword, MD5Password (salt), SASL (mechanism list), SASLContinue,
  SASLFinal, GSS/GSSContinue/SSPI (decoded for clean error reporting only). (unit)
- [ ] **C2.3** Backend `ParameterStatus`, `BackendKeyData`, `ReadyForQuery`
  (transaction status). (unit)
- [ ] **C2.4** Backend `RowDescription` (field: name, table OID, column attr,
  type OID, type size, type modifier, format), `NoData`,
  `ParameterDescription`. (unit)
- [ ] **C2.5** Backend `DataRow` (column slices, null handling), `CommandComplete`
  (tag -> command + affected rows as **long** / insert OID), `EmptyQueryResponse`,
  `PortalSuspended`. (unit)
- [ ] **C2.6** Backend `ParseComplete`, `BindComplete`, `CloseComplete`,
  `NotificationResponse` (pid, channel, payload), `NegotiateProtocolVersion`.
  (unit)
- [ ] **C2.7** Backend COPY messages (`CopyInResponse`, `CopyOutResponse`,
  `CopyBothResponse`, `CopyData`, `CopyDone`) and `FunctionCallResponse`. (unit)
- [ ] **C2.8** Frontend startup-phase encoders: `StartupMessage` (params),
  `SSLRequest`, `CancelRequest`. (`GSSENCRequest` omitted; GSS is out of scope.)
  (unit)
- [ ] **C2.9** Frontend auth responses: `PasswordMessage`, `SASLInitialResponse`,
  `SASLResponse`. (unit)
- [ ] **C2.10** Frontend simple query: `Query`. (unit)
- [ ] **C2.11** Frontend extended protocol: `Parse`, `Bind` (param formats,
  values, result formats), `Describe`, `Execute` (row limit), `Close`, `Sync`,
  `Flush`. (unit)
- [ ] **C2.12** Frontend `CopyData`, `CopyDone`, `CopyFail`, `FunctionCall`,
  `Terminate`. (unit)
- [ ] **C2.13** Golden round-trip tests using ground-truth fixtures captured from
  libpq/Wireshark (ADR-0003): encode each frontend message and compare; decode
  each backend message from captured bytes. (unit)

## Phase 3 -- Sans-I/O codec facade (pg-java-protocol)

- [ ] **C3.1** `ProtocolDecoder`: combine frame reader + message model; feed
  bytes, pull typed backend messages. Protocol-phase aware (startup vs normal).
  (unit)
- [ ] **C3.2** `ProtocolEncoder`: accept typed frontend messages, produce bytes
  to send. (unit)
- [ ] **C3.3** Property/fuzz tests: random and adversarial byte streams must
  never crash the decoder or over-allocate; they must produce either valid
  messages or a clean protocol error (principle 7). (unit)
- [ ] **C3.4** `module-info.java` for `pg-java-protocol`; verify it is a clean,
  dependency-free module (ADR-0002). (unit)

## Phase 4 -- Core foundations, no I/O (pg-java-core)

- [ ] **C4.1** Public native API skeleton (ADR-0006): connection/client type,
  configuration entry point, `Row` / `RowConsumer`, result summary, as interfaces
  with no implementation. (unit)
- [ ] **C4.2** Exception and warning model (ADR-0007): `PgException` hierarchy
  with full server fields and SQLSTATE-class subtypes; non-fatal warning channel.
  (unit)
- [ ] **C4.3** Event/listener SPI with no-op default: connection and statement
  lifecycle events, notices, notifications. Wired in from the start so later
  phases emit events instead of retrofitting hooks. (unit)
- [ ] **C4.4** Capability/version model (ADR-0004): derive a capability set from
  a server version; features/codecs query it. (unit)
- [ ] **C4.5** Buffer/memory management (ADR-0008): reusable buffers, configurable
  buffer sizing, and the optional max-message / max-single-value limits enforced
  pre-read (default unlimited). (unit)

## Phase 5 -- Transport and configuration (pg-java-core)

- [ ] **C5.1** Connection configuration model: host(s)/port(s), database, user,
  password, runtime parameters, timeouts, SSL settings, application_name,
  options. Immutable + builder. Passwords/secrets held as `char[]` or a
  `Supplier`/callback (never `String`), zeroed after use; `toString` and any
  logging redact them (principle 6). (unit)
- [ ] **C5.2** Connection string parsing: `postgresql://` URLs and key-value
  form, percent-decoding, multi-host, query parameters, precedence rules,
  env/`PG*` fallbacks (opt-in). (unit)
- [ ] **C5.3** `Transport` interface (read/write byte buffers, flush, close,
  TLS-upgrade hook) + an in-memory `ScriptedTransport` for tests. (unit)
- [ ] **C5.4** Programmable mock PostgreSQL server (test-only, ADR-0003) for
  driving auth/edge/violation scenarios. (unit)
- [ ] **C5.5** Blocking socket transport over `java.net.Socket`: connect with
  timeout, TCP options (keepalive, nodelay), read/write bridging to the protocol
  codec, `ReentrantLock`-guarded I/O (no monitor pinning). (it)

## Phase 6 -- TLS / transport security (pg-java-core)

- [ ] **C6.1** `SSLRequest` negotiation: send request, read `S`/`N`, upgrade the
  socket via `SSLContext` to an `SSLSocket`; fail closed on `N` when required.
  (it)
- [ ] **C6.2** `sslmode` semantics: disable, allow, prefer, require, verify-ca,
  verify-full (hostname verification), including the **prefer/allow reconnect
  dance** (try one transport, reconnect with the other on rejection). Trust
  material config (truststore, CA file, client cert/key for mutual TLS). Negative
  cases are tests, not afterthoughts (ADR-0003). (it)
- [ ] **C6.3** Capture TLS channel-binding data (`tls-server-end-point`) for
  SCRAM-PLUS; expose a `channel_binding=require` policy knob (downgrade
  protection). (unit + it)

## Phase 7 -- Startup and authentication (pg-java-core)

- [ ] **C7.1** Startup orchestration: send `StartupMessage`, handle
  `NegotiateProtocolVersion`, dispatch auth requests, accumulate
  `ParameterStatus` + `BackendKeyData` until `ReadyForQuery`. A FATAL
  `ErrorResponse` here maps to the auth/connection exception subtypes (C4.2).
  Tested with `ScriptedTransport`/mock server. (unit)
- [ ] **C7.2** Trust / `AuthenticationOk` path end-to-end over the blocking
  transport. **Milestone M1 groundwork.** (it)
- [ ] **C7.3** Cleartext password auth. Password handled as `char[]` and zeroed
  after the `PasswordMessage` is built. (unit + it)
- [ ] **C7.4** MD5 password auth (`md5(md5(password+user)+salt)`), known-vector
  tests; clear intermediate buffers. (unit + it)
- [ ] **C7.5** SASL `SCRAM-SHA-256` via the ongres SCRAM library (add dependency
  to core). Client-first/-final, server signature verification; SASLprep handled
  by the library; clear the password and SCRAM intermediates after the handshake.
  (it)
- [ ] **C7.6** `SCRAM-SHA-256-PLUS` channel binding over TLS (uses C6.3); honor
  `channel_binding=require`. (it)
- [ ] **C7.7** Post-auth session bootstrap: record server parameters
  (server_version -> capability set, client/server encoding -> Java charset,
  integer_datetimes, TimeZone, standard_conforming_strings), reject unsupported
  settings. (unit + it)

GSSAPI/SSPI authentication is out of scope for now (see "Out of scope").

## Phase 8 -- Streaming model and simple query (pg-java-core)

This phase delivers the walking skeleton **before** the type system, so codecs
can later be integration-tested through a real query path.

- [ ] **C8.1** Implement the streaming `Row` view (raw column access: text and
  bytes, by index and name) and `RowConsumer` (continue/stop signal) from the
  C4.1 skeleton. Values are exposed as text/bytes here; typed decoding arrives
  with the type system (Phase 9). (unit)
- [ ] **C8.2** Simple query executor as the single read/dispatch loop: send
  `Query`; route every backend message
  (RowDescription/DataRow/CommandComplete/EmptyQueryResponse/ErrorResponse/
  NoticeResponse/ParameterStatus/NotificationResponse) until `ReadyForQuery`;
  dispatch each `DataRow` to the `RowConsumer` as read (never buffering);
  multi-statement/multi-result; honor early-stop by draining cleanly; map
  `ErrorResponse` to the C4.2 hierarchy and set transaction-aborted state; return
  a per-statement summary (command tag, affected rows as **long**). **Milestone
  M1: SELECT 1 works.** (unit + it)
- [ ] **C8.3** Apply runtime `ParameterStatus` changes to live session state
  (especially `client_encoding` -> charset, `TimeZone`, `DateStyle`,
  `standard_conforming_strings`); emit warnings/notices via the event SPI. (unit
  + it)
- [ ] **C8.4** Aggregate/convenience helpers built strictly on C8.2's streaming
  primitive: collect to `List`, `forEach`, map-per-row, exactly-one /
  at-most-one, count. Each copies row data out of the transient `Row` view as
  needed. (unit + it)

## Phase 9 -- Type system and value codecs (pg-java-core)

Now testable through the Phase 8 executor with real round-trips.

- [ ] **C9.1** Codec SPI: `text`/`binary` encode+decode keyed by OID and Java
  type; a registry resolving (OID, format) <-> codec and Java-type -> default
  parameter codec; null handling and format negotiation. Built-in OIDs are global;
  user OIDs are per-connection/per-database (ADR-0004). (unit)
- [ ] **C9.2** Integrate codecs into the `Row` view so typed getters
  (`get(int, Class)` etc.) decode through the registry; aggregate helpers gain
  typed mapping. (unit + it)
- [ ] **C9.3** Scalar codecs: bool, int2/4/8, float4/8 (incl. NaN/Infinity),
  numeric (`BigDecimal`; NaN, and `Infinity`/`-Infinity` on PG14+ via capability),
  text/varchar/bpchar/name, bytea (hex + binary). (unit + it)
- [ ] **C9.4** Temporal codecs mapped to `java.time`, binary-preferred to avoid
  text/timezone parsing: date, time, timetz, timestamp, timestamptz (UTC micros
  since 2000-01-01), interval; handle +/-infinity sentinels and BC / large-year
  values. (unit + it)
- [ ] **C9.5** Misc scalars: uuid, json/jsonb, xml, money, bit/varbit,
  inet/cidr/macaddr/macaddr8. (unit + it)
- [ ] **C9.6** Array codec (text + binary, element OID, multi-dimension, null
  elements, lower bounds). (unit + it)
- [ ] **C9.7** Range and multirange types (multirange gated to PG14+ via
  capability). (unit + it)
- [ ] **C9.8** Per-connection/per-database type cache: look up unknown OIDs from
  `pg_type` (enums, domains, composites/records); composite and enum codecs.
  Never share user-type OIDs across databases. (epic) (unit + it)
- [ ] **C9.9** Unknown-type fallback (text/bytes passthrough) and a clear
  extension point for user-supplied codecs. (unit + it)

## Phase 10 -- Extended query protocol (pg-java-core)

- [ ] **C10.1** Single parameterized query: Parse/Bind/Describe/Execute/Sync
  using the **unnamed statement/portal** fast path for one-shot queries; encode
  params and decode results via codecs; reuse the exact same `RowConsumer`
  streaming primitive and helpers from Phase 8 (no separate read path). (unit +
  it)
- [ ] **C10.2** Prepared statement objects: explicit prepare, server statement
  naming, Describe for parameter + result metadata, reuse across executions.
  (unit + it)
- [ ] **C10.3** Per-connection prepared-statement cache (LRU keyed by SQL + param
  types) with deallocation on eviction, and transparent **re-prepare on "cached
  plan must not change result type" (0A000)** after DDL. (unit + it)
- [ ] **C10.4** Portals and fetch size: `Execute` with a row limit and
  `PortalSuspended` resumption, to bound how much the server sends at once. A
  server-side memory optimization layered under the same `RowConsumer` streaming;
  client-side row-at-a-time delivery already works without it. (unit + it)
- [ ] **C10.5** Pipelining / batched extended messages (multiple Bind/Execute
  before a single Sync) with correct error-boundary semantics. (epic) (unit + it)
- [ ] **C10.6** Result format policy: choose binary vs text per type/column;
  per-statement overrides. (unit + it)
- [ ] **C10.7** API-review checkpoint (ADR-0006): review and stabilize the native
  surface now that simple + extended paths exist. (no tests)

## Phase 11 -- Transactions and session state (pg-java-core)

- [ ] **C11.1** Transaction control: begin/commit/rollback, autocommit
  semantics, transaction status tracked from `ReadyForQuery`. (unit + it)
- [ ] **C11.2** Savepoints (create/release/rollback-to). (unit + it)
- [ ] **C11.3** Session settings API: isolation level, read-only/deferrable,
  search_path, application_name, arbitrary `SET`/`RESET`. (unit + it)

## Phase 12 -- Cancellation and timeouts (pg-java-core)

- [ ] **C12.1** Query cancellation: open a fresh side connection (reusing the
  connect path) and send `CancelRequest` using stored `BackendKeyData`; public
  `cancel()`. (it)
- [ ] **C12.2** Timeouts: client-side query/statement timeout that triggers
  cancellation (distinct from server-side `statement_timeout`), socket read
  timeouts, clean post-cancel recovery to `ReadyForQuery`. (unit + it)

## Phase 13 -- COPY (pg-java-core)

- [ ] **C13.1** COPY OUT: handle `CopyOutResponse`, stream `CopyData` to a
  consumer until `CopyDone`; expose row/byte stream API; respect the value-size
  limits (ADR-0008). (unit + it)
- [ ] **C13.2** COPY IN: handle `CopyInResponse`, stream `CopyData` from a
  producer, finish with `CopyDone` or abort with `CopyFail`. (unit + it)
- [ ] **C13.3** COPY format helpers (text, CSV, binary) layered on the streams.
  (unit + it)

## Phase 14 -- LISTEN / NOTIFY (pg-java-core)

- [ ] **C14.1** Design and document notification ownership: who owns the socket
  read side. Polling delivery (notifications drained on the next interaction or
  an explicit poll) is the baseline. **Background delivery** uses a dedicated
  reader (a virtual thread) on a connection the application has dedicated to
  listening; the conflict with the single-threaded-per-use contract is called out
  explicitly. Deliver via the event SPI. (epic) (unit + it)

## Phase 15 -- Large objects (pg-java-core)

- [ ] **C15.1** Large object API via `lo_*` server functions / fastpath
  (create/open/read/write/seek/unlink). Optional/advanced. (unit + it)

## Phase 16 -- Connection lifecycle (pg-java-core)

- [ ] **C16.1** Connection factory + reset/validation: `RESET ALL` and
  `DISCARD ALL` (rolling back any open transaction first, since `DISCARD ALL`
  cannot run in a transaction block), `SELECT 1` liveness, graceful `Terminate`.
  `DISCARD ALL` also clears the per-connection prepared-statement cache (C10.3).
  These reset/validate primitives are what an external pool needs; we ship them
  so HikariCP (or the JDBC `DataSource`/`ConnectionPoolDataSource`) can pool
  pg-java connections. (unit + it)

No built-in connection pool is planned (see "Out of scope"). The lifecycle
primitives above plus external pools cover the need.

## Phase 17 -- Multi-host and failover (pg-java-core)

- [ ] **C17.1** Multi-host support: connect across hosts, `targetServerType`
  (primary/secondary/any), simple load balancing, failover on connect. (it)

## Phase 18 -- Replication (pg-java-core, advanced/optional)

- [ ] **C18.1** Physical replication: `START_REPLICATION`, `CopyBothResponse`,
  standby status updates, keepalives. (it)
- [ ] **C18.2** Logical replication / decoding stream consumption. (it)

## Phase 19 -- Observability, resilience, core modularization (pg-java-core)

- [ ] **C19.1** Logging via the SLF4J API across connect/auth/query/error paths.
  Add `slf4j-api` as the only logging dependency (no binding shipped). Secrets
  never logged at any level; connection-string/config logging redacted. (unit)
- [ ] **C19.2** Tracing/metrics adapters over the C4.3 event SPI
  (OpenTelemetry/Micrometer-friendly); no hard dependency. (unit)
- [ ] **C19.3** Failure-injection and resilience tests: server closes mid-query,
  read timeout, malformed mid-stream messages, backend crash recovery; protocol-
  violation and resource-exhaustion hardening pass. (unit + it)
- [ ] **C19.4** `module-info.java` for `pg-java-core`; verify the module graph
  (SCRAM/SLF4J as named/automatic modules) before the JDBC layer depends on it.
  (unit)

## Phase 20 -- JDBC layer (pg-java-jdbc)

- [ ] **C20.1** Create the `pg-java-jdbc` module; register it in the parent;
  depend on core. Placeholder only. (no tests)
- [ ] **C20.2** `java.sql.Driver` + `DriverManager` auto-registration
  (`META-INF/services/java.sql.Driver`), `acceptsURL`, `getPropertyInfo`,
  URL/property translation to core config. (unit + it)
- [ ] **C20.3** `Connection`: wrap a core connection; autocommit, isolation,
  read-only, `close`, `isValid`, warnings chain, unwrap. (unit + it)
- [ ] **C20.4** `Statement`: execute / executeQuery / executeUpdate /
  executeLargeUpdate, multiple results, update counts, fetch size, max rows,
  escape processing. (unit + it)
- [ ] **C20.5** `ResultSet` (forward-only): `getXxx` by index/label, `wasNull`,
  conversions, null semantics, close/lifecycle, single-value streams
  (`getBinaryStream`/`getCharacterStream`). (unit + it)
- [ ] **C20.6** `ResultSetMetaData`. (unit + it)
- [ ] **C20.7** `PreparedStatement`: parameter setters, execute paths,
  `getMetaData`, `ParameterMetaData`. (unit + it)
- [ ] **C20.8** JDBC <-> core type mapping: `getObject`/`setObject`,
  `java.sql.Types`, `java.time` and legacy `java.sql` date/time, calendars/time
  zones. (unit + it)
- [ ] **C20.9** Batch execution (`addBatch`/`executeBatch`, large variants) over
  pipelining. (unit + it)
- [ ] **C20.10** `CallableStatement` (function and procedure invocation, OUT/
  INOUT handling). (unit + it)
- [ ] **C20.11** Generated keys (`RETURNING` integration), holdability,
  savepoints at the JDBC level. (unit + it)
- [ ] **C20.12** Scrollable/updatable result sets (server cursors where needed).
  (epic) (unit + it)
- [ ] **C20.13** `SQLException` mapping: `PgException` SQLSTATE classes ->
  transient/non-transient/integrity/syntax subtypes; warnings. (unit + it)
- [ ] **C20.14** JDBC wrapper objects: `Array`, `Blob`/`Clob`, `SQLXML`,
  `Struct`. (unit + it)
- [ ] **C20.15** `DatabaseMetaData` part 1: identifiers, capabilities, type info,
  version/feature flags. (unit + it)
- [ ] **C20.16** `DatabaseMetaData` part 2: schemas/tables/columns/keys/indexes/
  functions/procedures via catalog queries. (epic) (unit + it)
- [ ] **C20.17** `DataSource`, `ConnectionPoolDataSource`, `XADataSource` (XA via
  two-phase commit `PREPARE TRANSACTION`). (epic) (unit + it)
- [ ] **C20.18** `module-info.java` for `pg-java-jdbc` (requires `java.sql`).
  (unit)
- [ ] **C20.19** JDBC compliance / behavior conformance test suite. (it)

## Phase 21 -- Quality, packaging, release

- [ ] **C21.1** JMH benchmark module (connect, simple vs extended, COPY, codecs).
  (no tests)
- [ ] **C21.2** Virtual-thread pinning test under load (`-Djdk.tracePinnedThreads`)
  validating ADR-0001. (it)
- [ ] **C21.3** Differential test harness vs libpq/pgjdbc: identical queries,
  diff values and types (ADR-0003). (it)
- [ ] **C21.4** Coverage gates (JaCoCo) and quality thresholds in CI. (no tests)
- [ ] **C21.5** Expanded fuzzing of decoders and type codecs. (unit)
- [ ] **C21.6** Javadoc, user guide, and a published docs site. (no tests)
- [ ] **C21.7** PostgreSQL version matrix in CI (recent maintained majors). (it)
- [ ] **C21.8** Release engineering: semantic versioning, changelog, artifact
  signing, Maven Central deployment, reproducible builds. (no tests)

---

## Cross-cutting concerns (apply throughout, not separate phases)

- **Encoding:** honor `client_encoding`, including runtime changes via
  `ParameterStatus`; map to a Java `Charset`; encode all strings accordingly.
- **Secret handling:** never log passwords/keys/tokens at any level; hold them in
  `char[]`/`byte[]` or suppliers, never `String`; zero them after use; clear
  channel-binding and SCRAM intermediates; redact secrets in `toString` and
  config dumps.
- **Untrusted server input:** decoders never crash on malformed input; oversized
  payloads are rejected pre-read against the optional size limits (ADR-0008).
  Limits default to unlimited, so applications expecting hostile servers should
  set them.
- **Allocation discipline:** reuse buffers where it does not compromise clarity;
  release large transient allocations promptly.
- **Thread-safety contract:** a core connection is single-threaded per logical
  use; the application is responsible for not sharing one concurrently (there is
  no built-in pool). A connection may be carried by a virtual thread; guard
  internal critical sections with `ReentrantLock` (never `synchronized` across
  I/O) per ADR-0001.
- **Streaming-first (ADR-0005):** every result flows through the row-at-a-time
  `RowConsumer`; large result sets and COPY must never require buffering the
  whole payload in memory. Buffered conveniences are built on the streaming path,
  not beside it.
- **Capability gating (ADR-0004):** version-dependent features check the
  capability set rather than assuming.
- **Logging:** SLF4J API only; the protocol module stays log-free.

## Open questions to revisit (track as new ADRs when decided)

1. Single large-value streaming (LOB-style streaming of one multi-hundred-MB
   column) beyond the row-streaming of ADR-0005 and the pre-read size limits of
   ADR-0008.
2. JSON: stay codec-agnostic (return text/bytes) or offer optional Jackson/JSON-P
   adapters in a separate module.

## Out of scope (for now)

These are deliberately excluded from the current plan and can be reconsidered
later as their own ADRs:

- **Built-in connection pool.** Not planned any time soon. The core ships the
  connection lifecycle primitives (reset/validate/liveness, Phase 16) that an
  external pool (HikariCP, or the JDBC `DataSource`/`ConnectionPoolDataSource`)
  needs; that covers the need without a bespoke pool.
- **Async/reactive API.** Not planned. Virtual threads make blocking-style code
  scale to the relevant connection counts (ADR-0001), so a second non-blocking
  code path would be cost without benefit. Only the byte-level codecs would carry
  over if it were ever reconsidered.
- **GSSAPI/Kerberos authentication** and **GSS transport encryption**
  (`GSSENCRequest`). The protocol layer still decodes the related backend
  messages so an unexpected GSS request is reported with a clear error, but no
  GSS auth or encryption flow is implemented.

## Suggested commit message convention

`<area>: <imperative summary>` where area is one of `protocol`, `core`, `jdbc`,
`build`, `docs`, `test` (e.g. `protocol: add DataRow decoder`). Plaintext ASCII,
no AI attribution trailers.
