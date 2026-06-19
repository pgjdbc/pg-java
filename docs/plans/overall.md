# pg-java Implementation Plan

This is the master, step-by-step plan for building pg-java from nothing to a
full-featured, PostgreSQL-specific driver with a JDBC layer on top.

## How to use this document

- Every numbered item (C0.1, C1.1, ...) is intended to be **one atomic commit**.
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
   not contort the core API to fit JDBC.
2. **Sans-I/O core.** Protocol encoding/decoding and the connection state
   machine are pure and operate on in-memory buffers. They never touch a socket.
   I/O is a thin, swappable layer on top. This keeps the core testable without a
   server and keeps a future async transport additive.
3. **Strict layering.** `pg-java-jdbc` -> `pg-java-core` -> `pg-java-protocol`.
   No reverse or cyclic dependencies. JDBC types (`java.sql.*`) never leak below
   the JDBC module.
4. **Minimal dependencies.** `pg-java-protocol` stays dependency-free.
   `pg-java-core` takes only carefully chosen runtime deps (SCRAM, and SLF4J as
   the logging API). Everything else is test/build scope.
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
7. **Fidelity in errors.** Surface full PostgreSQL error/notice fields
   (SQLSTATE, severity, message, detail, hint, position, schema/table/column,
   constraint, file/line/routine).
8. **Security by default.** Validate message lengths, bound allocations, support
   TLS and channel binding, default to safe SSL behavior.
9. **Plaintext ASCII only** in all source, docs, comments, and commit messages.

## Architectural decisions (decide early, record as ADRs)

These are written up as ADR commits in Phase 0 so the rationale is durable.

### ADR-0001: I/O and concurrency model (the big one)

**Decision: sans-I/O protocol core + a pluggable transport, blocking socket
transport first, no Netty. Baseline Java 21 makes virtual threads a first-class
part of this choice.**

Targeting Java 21+ is what makes the opinionated I/O choice clean rather than a
compromise: virtual threads (stable since Java 21) let simple, blocking-style
code scale to very large connection counts without an event loop, so we get the
simplicity of blocking I/O and the scalability usually associated with async.

Reasoning over the options:

- **Blocking I/O (`java.net.Socket`) on virtual threads.** Simplest to get
  correct; one logical connection maps to blocking read/write calls. On Java 21+
  these calls run on virtual threads, so "one thread per connection" scales to
  hundreds of thousands of connections without an event loop. This is the chosen
  first and default transport, and virtual threads are why it is also the
  long-term default rather than a stopgap.
- **Java NIO (selectors / `SocketChannel`), roll our own event loop.** Enables
  non-blocking and reactive use but is significantly more complex and easy to get
  subtly wrong. With virtual threads available, its main historical justification
  (scaling without thread-per-connection) largely goes away. Deferred, and kept
  possible by the sans-I/O design only if a reactive API is later demanded.
- **Netty.** Battle-tested async (r2dbc-postgresql uses it) but it is a large,
  opinionated dependency that would couple the core to its buffer and threading
  model. The core must stay clean, and virtual threads remove the need for it, so
  **we do not depend on Netty.**

**Virtual-thread discipline (required throughout):** never hold a `synchronized`
monitor across a blocking I/O call; use `ReentrantLock` instead, so virtual
threads are never pinned to carrier threads. Avoid thread-locals for per-call
state on hot paths. Do not assume a bounded platform-thread pool.

The key enabler is the **sans-I/O split**:

- `pg-java-protocol` provides pure codecs and an incremental decoder/encoder
  that operate on byte buffers. Feed it inbound bytes, pull typed messages out;
  hand it outbound messages, pull bytes to send. No sockets, no threads.
- `pg-java-core` defines a `Transport` interface (move bytes, flush, close,
  upgrade-to-TLS) and a connection state machine that drives the protocol codec.
  The first `Transport` implementation is blocking sockets. A future NIO/async
  transport can drive the exact same state machine.

Net effect: the protocol logic and the connection lifecycle are unit-testable
with an in-memory transport that replays scripted byte sequences, and async is a
later, additive transport rather than a rewrite.

### ADR-0002: Module boundaries and dependency policy

- `pg-java-protocol`: pure wire codecs + sans-I/O framing/state primitives.
  Zero runtime dependencies. No I/O. No JDBC.
- `pg-java-core`: transport, connection lifecycle, authentication, type system,
  executor, public API, pooling. Runtime deps limited to SCRAM (ongres) and the
  SLF4J API. May use `java.net`, `javax.net.ssl`, `java.time`.
- `pg-java-jdbc`: `java.sql.*` implemented on `pg-java-core`.
- Logging via the **SLF4J API** (`slf4j-api` only; no bundled binding, so the
  application chooses the backend). The protocol module stays log-free.

### ADR-0003: Testing strategy

- Unit tests (JUnit 5) live in each module; protocol and state-machine tests use
  in-memory transports and captured byte vectors ("golden" fixtures).
- Integration tests use Testcontainers + a PostgreSQL image, run via the Failsafe
  plugin in a dedicated profile so a normal `mvn test` does not require Docker.
- A version matrix (recent supported PostgreSQL majors) runs the integration
  suite in CI.
- Protocol decoders get fuzz/property tests to harden against malformed input.

### ADR-0004: Supported surface and baselines

- Build/runtime baseline Java 21. Virtual threads are used internally by the
  blocking transport; code follows the virtual-thread discipline in ADR-0001.
- Wire protocol 3.0, with `NegotiateProtocolVersion` handling so newer servers
  that offer 3.x can be talked to safely.
- Assume `integer_datetimes` (always true on modern servers); detect and reject
  otherwise.
- Supported server versions: recent maintained PostgreSQL majors (pinned in the
  CI matrix, revisited per release).
- GSSAPI/Kerberos authentication and GSS transport encryption are **out of scope
  for now** (see "Out of scope" below). The protocol model still decodes the
  related backend messages so they can be reported cleanly, but no auth flow is
  implemented.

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
  fetch sizing via portals (C9.4) is a memory optimization on the server side; it
  is not required for client-side streaming to work.
- The row view handed to the consumer is only guaranteed valid for the duration
  of that callback (it may reuse backing buffers); consumers that need to retain
  data copy it out. Aggregate helpers handle this copying for the caller.
- **Aggregate/convenience helpers are thin wrappers** over the streaming
  primitive: collect to `List`, fetch exactly-one / at-most-one, map each row,
  count, `forEach`, etc. They must not introduce a second, separate read path.

This keeps large result sets safe by default and makes the buffered conveniences
a strict superset built from the same code path.

## Milestones

- **M1 Walking skeleton:** connect to a trust-auth server, run `SELECT 1` via the
  simple query protocol, read the row. (through Phase 8)
- **M2 Real-world connect:** TLS + SCRAM auth + the common scalar/temporal types.
  (through Phase 7, 6)
- **M3 Parameterized & prepared:** extended protocol, prepared statements,
  statement cache, transactions, cancellation. (through Phase 11)
- **M4 Full PostgreSQL features:** COPY, LISTEN/NOTIFY, arrays/json/ranges,
  pooling. (through Phase 15)
- **M5 JDBC:** a usable JDBC driver atop core. (through Phase 18)
- **M6 Production hardening:** benchmarks, modularization, docs, release, version
  matrix. (Phase 19)

---

## Phase 0 -- Foundations and decisions

- [x] **C0.1** Scaffold parent + `pg-java-protocol` + `pg-java-core` Maven
  modules with placeholder `package-info.java`. (no tests) [DONE]
- [ ] **C0.2** Add this plan (`docs/plans/overall.md`). (no tests)
- [ ] **C0.3** ADR-0001: I/O and concurrency model. (no tests)
- [ ] **C0.4** ADR-0002: module boundaries and dependency policy. (no tests)
- [ ] **C0.5** ADR-0003: testing strategy. (no tests)
- [ ] **C0.6** ADR-0004: supported surface and baselines. (no tests)
- [ ] **C0.7** Build hardening: `maven-enforcer-plugin` (require Java 21, ban
  duplicate/convergent deps), configure Surefire and Failsafe, set up the
  integration-test profile. (no tests)
- [ ] **C0.8** Code style + static analysis: formatter config (ASCII-safe),
  `.editorconfig`, optional SpotBugs/Error Prone wiring. (no tests)
- [ ] **C0.9** CI workflow (GitHub Actions): build + unit tests on push/PR;
  separate job for the integration matrix. (no tests)
- [ ] **C0.10** Test-support: add JUnit 5 (already managed) usage and a
  Testcontainers-based `PostgresIntegrationTest` base class; a smoke test that
  starts a container and asserts it is reachable (no driver yet). (it)

## Phase 1 -- Protocol primitives (pg-java-protocol)

- [ ] **C1.1** Buffer utilities: growable big-endian write buffer and a read
  cursor over `ByteBuffer`/`byte[]`; helpers for int8/16/32, C-strings,
  length-prefixed bodies, byte slices. (unit)
- [ ] **C1.2** Protocol constants: version codes (3.0 = 196608, SSL/GSS request
  codes), frontend/backend message type bytes, auth request subtypes,
  transaction-status indicators, format codes, and an initial well-known OID
  catalog. (unit)
- [ ] **C1.3** Frame reader (sans-I/O incremental decoder): accumulate bytes,
  emit `(type, payload-slice)` frames, handle partial/fragmented input and the
  startup-phase messages that have no type byte. Length-bound guard against
  oversized frames. (unit)
- [ ] **C1.4** Frame writer: emit typed messages (type + length + body) and the
  untyped startup-phase messages. (unit)

## Phase 2 -- Message model and codecs (pg-java-protocol)

Backend messages first (we must read them), then frontend.

- [ ] **C2.1** Backend `ErrorResponse`/`NoticeResponse` with full field parsing
  (severity, SQLSTATE, message, detail, hint, position, internal position/query,
  where, schema/table/column/datatype/constraint, file/line/routine). (unit)
- [ ] **C2.2** Backend authentication family decode: Ok, KerberosV5,
  CleartextPassword, MD5Password (salt), SASL (mechanism list), SASLContinue,
  SASLFinal, GSS/GSSContinue/SSPI. (unit)
- [ ] **C2.3** Backend `ParameterStatus`, `BackendKeyData`, `ReadyForQuery`
  (transaction status). (unit)
- [ ] **C2.4** Backend `RowDescription` (field: name, table OID, column attr,
  type OID, type size, type modifier, format), `NoData`,
  `ParameterDescription`. (unit)
- [ ] **C2.5** Backend `DataRow` (column slices, null handling), `CommandComplete`
  (tag -> command + affected rows / insert OID), `EmptyQueryResponse`,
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
- [ ] **C2.13** Golden round-trip tests: encode each frontend message to bytes
  and compare against captured fixtures; decode each backend message from
  captured fixtures. (unit)

## Phase 3 -- Sans-I/O codec facade (pg-java-protocol)

- [ ] **C3.1** `ProtocolDecoder`: combine frame reader + message model; feed
  bytes, pull typed backend messages. Protocol-phase aware (startup vs normal).
  (unit)
- [ ] **C3.2** `ProtocolEncoder`: accept typed frontend messages, produce bytes
  to send. (unit)
- [ ] **C3.3** Property/fuzz tests: random and adversarial byte streams must
  never crash the decoder or over-allocate; they must produce either valid
  messages or a clean protocol error. (unit)

## Phase 4 -- Core transport (pg-java-core)

- [ ] **C4.1** Connection configuration model: host(s)/port(s), database, user,
  password, runtime parameters, timeouts, SSL settings, application_name,
  options. Immutable + builder. Passwords/secrets are held as `char[]` or a
  `Supplier`/callback (never `String`) and are zeroed after use; `toString` and
  any logging must redact them. (unit)
- [ ] **C4.2** Connection string parsing: `postgresql://` URLs and key-value
  form, percent-decoding, multi-host, query parameters, precedence rules,
  env/`PG*` fallbacks (opt-in). (unit)
- [ ] **C4.3** `Transport` interface (read/write byte buffers, flush, close,
  TLS-upgrade hook) + an in-memory `ScriptedTransport` for tests. (unit)
- [ ] **C4.4** Blocking socket transport over `java.net.Socket`: connect with
  timeout, TCP options (keepalive, nodelay), read/write bridging to the protocol
  codec, `ReentrantLock`-guarded I/O (no monitor pinning). (it)

## Phase 5 -- TLS / transport security (pg-java-core)

- [ ] **C5.1** `SSLRequest` negotiation: send request, read `S`/`N`, upgrade the
  socket via `SSLContext` to an `SSLSocket`; fail closed on `N` when required.
  (it)
- [ ] **C5.2** `sslmode` semantics: disable, allow, prefer, require, verify-ca,
  verify-full (hostname verification). Trust material config (truststore, CA
  file, client cert/key for mutual TLS). (it)
- [ ] **C5.3** Capture the TLS channel-binding data (`tls-server-end-point`)
  needed later by SCRAM-PLUS. (unit + it)

GSS transport encryption (`GSSENCRequest`) is out of scope for now (see "Out of
scope").

## Phase 6 -- Startup and authentication (pg-java-core)

- [ ] **C6.1** Startup state machine: send `StartupMessage`, handle
  `NegotiateProtocolVersion`, dispatch auth requests, accumulate
  `ParameterStatus` + `BackendKeyData` until `ReadyForQuery`. Driven via the
  sans-I/O codec; tested with `ScriptedTransport`. (unit)
- [ ] **C6.2** Trust / `AuthenticationOk` path end-to-end over the blocking
  transport. **Milestone M1 groundwork.** (it)
- [ ] **C6.3** Cleartext password auth. Password handled as `char[]` and zeroed
  after the `PasswordMessage` is built. (unit + it)
- [ ] **C6.4** MD5 password auth (`md5(md5(password+user)+salt)`), known-vector
  tests; clear intermediate buffers. (unit + it)
- [ ] **C6.5** SASL `SCRAM-SHA-256` via the ongres SCRAM library (add dependency
  to core). Client-first/-final, server signature verification; clear the
  password and SCRAM intermediates after the handshake. (it)
- [ ] **C6.6** `SCRAM-SHA-256-PLUS` channel binding over TLS (uses C5.3). (it)
- [ ] **C6.7** Post-auth session bootstrap: record server parameters
  (server_version, client/server encoding -> Java charset, integer_datetimes,
  TimeZone, standard_conforming_strings), reject unsupported settings. (unit + it)

GSSAPI/SSPI authentication is out of scope for now (see "Out of scope").

## Phase 7 -- Type system and value codecs (pg-java-core)

- [ ] **C7.1** Codec SPI: `text`/`binary` encode+decode keyed by OID and Java
  type; a registry resolving (OID, format) <-> codec and Java-type -> default
  parameter codec; null handling and format negotiation. (unit)
- [ ] **C7.2** Scalar codecs: bool, int2/4/8, float4/8 (incl. NaN/Infinity),
  numeric (`BigDecimal`, incl. NaN), text/varchar/bpchar/name, bytea (hex +
  binary). (unit + it)
- [ ] **C7.3** Temporal codecs mapped to `java.time`: date, time, timetz,
  timestamp, timestamptz, interval; binary form uses the 2000-01-01 epoch and
  microsecond resolution; handle +/-infinity sentinels. (unit + it)
- [ ] **C7.4** Misc scalars: uuid, json/jsonb, xml, money, bit/varbit,
  inet/cidr/macaddr/macaddr8. (unit + it)
- [ ] **C7.5** Array codec (text + binary, element OID, multi-dimension, null
  elements, lower bounds). (unit + it)
- [ ] **C7.6** Range and multirange types. (unit + it)
- [ ] **C7.7** Type cache: look up unknown OIDs from `pg_type` (enums, domains,
  composites/records); composite and enum codecs. (unit + it)
- [ ] **C7.8** Unknown-type fallback (text/bytes passthrough) and a clear
  extension point for user-supplied codecs. (unit + it)

## Phase 8 -- Simple query protocol and streaming model (pg-java-core)

- [ ] **C8.1** Define the streaming result API (ADR-0005): a `Row` view
  (column access by index/name, decoded via codecs, valid only within the
  callback) and a `RowConsumer` that returns a continue/stop signal. This is the
  single primitive every query path feeds; no buffered result type exists yet.
  (unit)
- [ ] **C8.2** Simple query executor: send `Query`, consume the message stream
  (RowDescription/DataRow/CommandComplete/EmptyQueryResponse) across multiple
  statements/result sets until `ReadyForQuery`, dispatching each `DataRow` to the
  `RowConsumer` as it is read (never buffering the set). Honor an early-stop
  signal by draining cleanly to `ReadyForQuery`. Return a per-statement summary
  (command tag, affected rows). **Milestone M1: SELECT 1 works.** (unit + it)
- [ ] **C8.3** Aggregate/convenience helpers built strictly on C8.2's streaming
  primitive: collect to `List`, `forEach`, map-per-row, exactly-one /
  at-most-one, count. Each copies row data out of the transient `Row` view as
  needed. (unit + it)
- [ ] **C8.4** Asynchronous-message handling during queries: `ParameterStatus`,
  `NoticeResponse`, `NotificationResponse` can arrive at any time; route them
  without corrupting result parsing. (unit + it)
- [ ] **C8.5** Error handling: map `ErrorResponse` to a `PgException` hierarchy
  with full fields; mark the connection/transaction state (aborted until
  rollback) and drain to `ReadyForQuery`. (unit + it)

## Phase 9 -- Extended query protocol (pg-java-core)

- [ ] **C9.1** Single parameterized query: Parse/Bind/Describe/Execute/Sync;
  encode params and decode results via codecs; reuse the exact same `RowConsumer`
  streaming primitive and aggregate helpers from Phase 8 (no separate read path).
  (unit + it)
- [ ] **C9.2** Prepared statement objects: explicit prepare, server statement
  naming, Describe for parameter + result metadata, reuse across executions.
  (unit + it)
- [ ] **C9.3** Per-connection prepared-statement cache (LRU keyed by SQL + param
  types) with deallocation on eviction. (unit + it)
- [ ] **C9.4** Portals and fetch size: `Execute` with a row limit and
  `PortalSuspended` resumption, to bound how much the server sends at once. This
  is a server-side memory optimization layered under the same `RowConsumer`
  streaming; client-side row-at-a-time delivery already works without it. (unit
  + it)
- [ ] **C9.5** Pipelining / batched extended messages (multiple Bind/Execute
  before a single Sync) with correct error-boundary semantics. (unit + it)
- [ ] **C9.6** Result format policy: choose binary vs text per type/column;
  per-statement overrides. (unit + it)

## Phase 10 -- Transactions and session state (pg-java-core)

- [ ] **C10.1** Transaction control: begin/commit/rollback, autocommit
  semantics, transaction status tracked from `ReadyForQuery`. (unit + it)
- [ ] **C10.2** Savepoints (create/release/rollback-to). (unit + it)
- [ ] **C10.3** Session settings API: isolation level, read-only/deferrable,
  search_path, application_name, arbitrary `SET`/`RESET`. (unit + it)

## Phase 11 -- Cancellation and timeouts (pg-java-core)

- [ ] **C11.1** Query cancellation: open a side connection and send
  `CancelRequest` using stored `BackendKeyData`; public `cancel()`. (it)
- [ ] **C11.2** Query/statement timeouts that trigger cancellation; socket read
  timeouts; clean post-cancel recovery. (unit + it)

## Phase 12 -- COPY (pg-java-core)

- [ ] **C12.1** COPY OUT: handle `CopyOutResponse`, stream `CopyData` to a
  consumer until `CopyDone`; expose row/byte stream API. (unit + it)
- [ ] **C12.2** COPY IN: handle `CopyInResponse`, stream `CopyData` from a
  producer, finish with `CopyDone` or abort with `CopyFail`. (unit + it)
- [ ] **C12.3** COPY format helpers (text, CSV, binary) layered on the streams.
  (unit + it)

## Phase 13 -- LISTEN / NOTIFY (pg-java-core)

- [ ] **C13.1** Asynchronous notifications: deliver `NotificationResponse` to
  registered listeners; support both polling and background delivery; document
  threading guarantees. (unit + it)

## Phase 14 -- Large objects (pg-java-core)

- [ ] **C14.1** Large object API via `lo_*` server functions / fastpath
  (create/open/read/write/seek/unlink). Optional/advanced. (unit + it)

## Phase 15 -- Connection lifecycle and pooling (pg-java-core)

- [ ] **C15.1** Connection factory + reset/validation (`RESET ALL`,
  `DISCARD ALL`, `SELECT 1` liveness), graceful `Terminate`. (unit + it)
- [ ] **C15.2** Built-in bounded pool: borrow/return, max size, acquire timeout,
  idle eviction, leak detection, fairness; designed so external pools (e.g.
  HikariCP) remain usable instead. (unit + it)
- [ ] **C15.3** Multi-host support: connect across hosts, `targetServerType`
  (primary/secondary/any), simple load balancing, failover on connect. (it)

## Phase 16 -- Replication (pg-java-core, advanced/optional)

- [ ] **C16.1** Physical replication: `START_REPLICATION`, `CopyBothResponse`,
  standby status updates. (it)
- [ ] **C16.2** Logical replication / decoding stream consumption. (it)

## Phase 17 -- Observability and resilience (pg-java-core)

- [ ] **C17.1** Logging via the SLF4J API across connect/auth/query/error paths.
  Add `slf4j-api` as the only logging dependency (no binding shipped). Secrets
  are never logged at any level; connection-string/config logging is redacted.
  (unit)
- [ ] **C17.2** Listener/metrics SPI (connection and statement lifecycle events)
  suitable for OpenTelemetry/Micrometer adapters; no hard dependency. (unit)
- [ ] **C17.3** Protocol-violation and resource-exhaustion hardening pass
  (max message size, bounded buffers, defensive close). (unit)

## Phase 18 -- JDBC layer (pg-java-jdbc)

- [ ] **C18.1** Create the `pg-java-jdbc` module; register it in the parent;
  depend on core. Placeholder only. (no tests)
- [ ] **C18.2** `java.sql.Driver` + `DriverManager` auto-registration
  (`META-INF/services/java.sql.Driver`), `acceptsURL`, `getPropertyInfo`,
  URL/property translation to core config. (unit + it)
- [ ] **C18.3** `Connection`: wrap a core connection; autocommit, isolation,
  read-only, `close`, `isValid`, warnings chain, unwrap. (unit + it)
- [ ] **C18.4** `Statement`: execute / executeQuery / executeUpdate /
  executeLargeUpdate, multiple results, update counts, fetch size, max rows,
  escape processing. (unit + it)
- [ ] **C18.5** `ResultSet` (forward-only): `getXxx` by index/label, `wasNull`,
  conversions, null semantics, close/lifecycle. (unit + it)
- [ ] **C18.6** `ResultSetMetaData`. (unit + it)
- [ ] **C18.7** `PreparedStatement`: parameter setters, execute paths,
  `getMetaData`, `ParameterMetaData`. (unit + it)
- [ ] **C18.8** JDBC <-> core type mapping: `getObject`/`setObject`,
  `java.sql.Types`, `java.time` and legacy `java.sql` date/time, calendars/time
  zones. (unit + it)
- [ ] **C18.9** Batch execution (`addBatch`/`executeBatch`, large variants) over
  pipelining. (unit + it)
- [ ] **C18.10** `CallableStatement` (function and procedure invocation, OUT/
  INOUT handling). (unit + it)
- [ ] **C18.11** Generated keys (`RETURNING` integration), holdability,
  savepoints at the JDBC level. (unit + it)
- [ ] **C18.12** Scrollable/updatable result sets (server cursors where needed).
  (unit + it)
- [ ] **C18.13** `SQLException` mapping: SQLSTATE classes -> transient/
  non-transient/integrity/syntax subtypes; warnings. (unit + it)
- [ ] **C18.14** JDBC wrapper objects: `Array`, `Blob`/`Clob`, `SQLXML`,
  `Struct`. (unit + it)
- [ ] **C18.15** `DatabaseMetaData` part 1: identifiers, capabilities, type info,
  version/feature flags. (unit + it)
- [ ] **C18.16** `DatabaseMetaData` part 2: schemas/tables/columns/keys/indexes/
  functions/procedures via catalog queries. (unit + it)
- [ ] **C18.17** `DataSource`, `ConnectionPoolDataSource`, `XADataSource` (XA via
  two-phase commit `PREPARE TRANSACTION`). (unit + it)
- [ ] **C18.18** JDBC compliance / behavior conformance test suite. (it)

## Phase 19 -- Quality, packaging, release

- [ ] **C19.1** JMH benchmark module (connect, simple vs extended, COPY, codecs).
  (no tests)
- [ ] **C19.2** JPMS `module-info.java` for each module; verify clean module
  graph. (unit)
- [ ] **C19.3** Coverage gates (JaCoCo) and quality thresholds in CI. (no tests)
- [ ] **C19.4** Expanded fuzzing of decoders and type codecs. (unit)
- [ ] **C19.5** Javadoc, user guide, and a published docs site. (no tests)
- [ ] **C19.6** PostgreSQL version matrix in CI (recent maintained majors). (it)
- [ ] **C19.7** Release engineering: semantic versioning, changelog, artifact
  signing, Maven Central deployment, reproducible builds. (no tests)

---

## Cross-cutting concerns (apply throughout, not separate phases)

- **Encoding:** honor `client_encoding`; map to a Java `Charset`; encode all
  strings accordingly.
- **Secret handling:** never log passwords/keys/tokens at any level; hold them in
  `char[]`/`byte[]` or suppliers, never `String`; zero them after use; clear
  channel-binding and SCRAM intermediates. Redact secrets in `toString` and
  config dumps.
- **Allocation discipline:** bound every length read from the wire; reuse buffers
  where it does not compromise clarity.
- **Thread-safety contract:** document that a core connection is single-threaded
  per logical use; the pool mediates sharing. A connection may be carried by a
  virtual thread; guard internal critical sections with `ReentrantLock` (never
  `synchronized` across I/O) per ADR-0001.
- **Streaming-first (ADR-0005):** every result flows through the row-at-a-time
  `RowConsumer`; large result sets and COPY must never require buffering the
  whole payload in memory. Buffered conveniences are built on the streaming path,
  not beside it.
- **Logging:** SLF4J API only; the protocol module stays log-free.

## Open questions to revisit (track as new ADRs when decided)

1. Async/reactive transport: whether one is even needed given virtual threads,
   and if so roll-our-own NIO event loop vs a thin Flow-based API once the
   blocking path is solid (kept open by sans-I/O).
2. JSON: stay codec-agnostic (return text/bytes) or offer optional Jackson/JSON-P
   adapters in a separate module.
3. Built-in pool scope: how feature-rich before deferring to external pools.

## Out of scope (for now)

These are deliberately excluded from the current plan and can be reconsidered
later as their own ADRs:

- **GSSAPI/Kerberos authentication** and **GSS transport encryption**
  (`GSSENCRequest`). The protocol layer still decodes the related backend
  messages so an unexpected GSS request is reported with a clear error, but no
  GSS auth or encryption flow is implemented.

## Suggested commit message convention

`<area>: <imperative summary>` where area is one of `protocol`, `core`, `jdbc`,
`build`, `docs`, `test` (e.g. `protocol: add DataRow decoder`). Plaintext ASCII,
no AI attribution trailers.
