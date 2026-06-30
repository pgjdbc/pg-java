# pg-java: Deep-Dive Analysis

Status: review snapshot as of 2026-06-29 (commit bb590fa, branch master).
Scope: architecture, dependencies, implementation, code quality, security,
performance, concurrency, testing, and tooling across all five modules.

This report was produced by reading the actual source (not just the docs) across
pg-java-protocol, pg-java-core, pg-java-jdbc, pg-java-pgjdbc-compat, and
pg-java-coverage, and cross-checking the code against the 13 ADRs and the master
plan in docs/plans/overall.md. Findings carry file:line references and a severity
tag. All text is plain ASCII.

---

## 1. Executive summary

pg-java is a from-scratch, PostgreSQL-native JVM driver with a JDBC adapter layered
on top. It is far more mature than the README admits: 234 commits over ten days
(2026-06-19 to 2026-06-29), ~36,000 lines of Java across the modules, 140 test
files, and 107 of 127 roadmap items checked off through the JDBC layer. The README's
"there is no usable driver code yet" is stale and should be the first thing fixed.

The engineering quality is high and unusually disciplined for a 0.1.0 project:

- A clean, strictly-layered, sans-I/O design: pure wire codecs (protocol) under
  blocking orchestration (core) under a thin java.sql adapter (jdbc).
- Genuinely zero-dependency protocol module; a minimal, license-clean runtime tree
  for core (four ongres SCRAM jars + slf4j-api).
- Modern Java 21 throughout (records, sealed interfaces, pattern switch), with a
  real virtual-thread non-pinning discipline (ReentrantLock, no synchronized across
  I/O) that holds in the project's own code.
- Best-in-class testing strategy for the domain: spec-derived golden wire fixtures
  (independent of the encoder, so a codec bug cannot agree with itself), seeded
  deterministic fuzzing, an in-memory mock server, and a broad real-PostgreSQL plus
  real-PgBouncer integration suite.
- Exceptional documentation: 13 tight ADRs and an atomic-commit roadmap, with
  decisions grounded in concrete PostgreSQL and middleware realities.

The security posture is sound at the implementation level. SCRAM is delegated to the
vetted ongres library (server-signature verification is actually invoked; channel
binding downgrade protection is correct), TLS uses real JSSE endpoint identification
for verify-full, secrets are clearable char[]/byte[] and never logged, and there is
no insecure randomness anywhere in main source. No Critical or High security
implementation flaws were found. The notable security gaps are policy/posture and
documentation drift, not exploitable bugs.

The most important non-security issues are a handful of contract-fidelity gaps where
the code and the docs disagree (the pull stream does not auto-close on drain;
QueryMode.SIMPLE is not honored; the compat PSQLException factory is never wired;
JDBC query/network timeouts are stored but never enforced), plus the project-level
maturity gap that there is no CI yet, so most of the guarantees ADR-0003 promises
"in CI" are currently only run locally.

Overall: a strong foundation that is well on its way to "secure, fast, and the best."
The remaining work to get there is concentrated, well-understood, and mostly already
on the roadmap. Section 11 prioritizes it.

---

## 2. Project status: reality vs the README

| Signal | Reality |
| --- | --- |
| README claim | "Early development ... no usable driver code yet" (stale) |
| Commits | 234 over 2026-06-19 .. 2026-06-29 (140 core, 25 jdbc, 22 protocol, 22 docs) |
| Java LOC | protocol ~5.0k, core ~20.2k, jdbc ~9.6k, pgjdbc-compat ~1.5k |
| Test files | 140 (protocol 27 unit; core 25 unit + 76 IT; jdbc 8; compat 4) |
| Roadmap | 107 of 127 items done through Phase 23 (JDBC) |
| Implemented end-to-end | connect (TCP/TLS/Unix), trust/cleartext/MD5/SCRAM(+PLUS), simple + extended protocols, pull stream, scalar/temporal/array/range codecs, transactions, savepoints, cancellation/timeouts, prepared-statement cache, COPY, LISTEN/NOTIFY, large objects, multi-host, JDBC Driver/Connection/Statement/PreparedStatement/CallableStatement/ResultSet/DatabaseMetaData/DataSource/XA, and a pgjdbc property-compat driver |
| Genuinely open | CI, pipelining (C11.4), COPY format helpers, replication (Phase 21), tracing/metrics side modules, JDBC conformance suite, all of Phase 24 (benchmarks, coverage gates, differential harness, reproducible release) |

Action: rewrite README "Status" to match reality, and reconcile the stale roadmap
checkboxes (C0.6 enforcer, C0.7 license gate, C0.8 formatter are done in the build
but still unchecked in the plan), so "done vs planned" stays trustworthy.

---

## 3. Architecture and approach

### 3.1 The core bet

The driver makes one large architectural bet (ADR-0001) and follows it consistently:
codecs-only sans-I/O plus a pluggable blocking transport, virtual-thread friendly,
no Netty/NIO event loop, and no async/reactive API. On Java 21+ the caller's
(possibly virtual) thread blocks in driver calls; the driver must not pin it.

This is the right call for 2026. It yields one code path to build and test, maps
cleanly onto JDBC's blocking ResultSet.next(), and sidesteps the "second async code
path for no benefit" trap. The ADR is honest about the limits ("threads are not the
client-side bottleneck," not "unlimited connections"), which is a good sign of
engineering maturity rather than marketing.

### 3.2 Layering

```
pg-java-jdbc  ->  pg-java-core  ->  pg-java-protocol
(java.sql.*)      (orchestration)   (pure wire codecs, zero deps)
       ^
pg-java-pgjdbc-compat (org.postgresql.* surface)   pg-java-coverage (build-only aggregator)
```

The strict, one-directional layering is real and mostly honored. The protocol module
is genuinely dependency-free and I/O-free. Core owns transport, auth, the type
system, the executor, and the native API. JDBC is a thin adapter; java.sql.* is
confined to the jdbc and compat modules and does not leak down (verified: core's
public surface uses PgResultStream/Row/RowMetadata, not java.sql types).

One real layering deviation (see 6.4): six jdbc files import directly from the
protocol module (Oids, TransactionStatus), short-circuiting the "strictly jdbc ->
core -> protocol" chain stated in ADR-0002. It is still acyclic and downward, but it
is a boundary smell caused by core leaking a protocol type
(CoreConnection.transactionStatus() returns protocol.message.TransactionStatus).

### 3.3 Key design choices (all sound)

- Pull-first streaming (ADR-0005): the lowest primitive is a one-row-at-a-time cursor
  that never buffers the result set; forEach/map/collect/one are adapters on top.
- Unchecked exception tree (ADR-0007): PgException root carrying full PostgreSQL
  error fields, subtyped by SQLSTATE class so callers branch without string matching.
- Untrusted server bytes (ADR-0008): pre-read size limits checked before any buffer
  grows; decoders never crash or over-allocate on malformed input.
- Secrets clearable at boundaries, never logged (ADR-0010).
- Capability gating by server version + ParameterStatus (ADR-0004); protocol 3.0
  default with 3.2 opt-in; variable-length BackendKeyData/cancel keys handled.
- Pooler awareness (ADR-0013): a pooler-compatible mode plus real PgBouncer tests.

---

## 4. Module-by-module analysis

### 4.1 pg-java-protocol (wire codecs)

Architecture: four clean layers (buffer / framing / message / facade). Backend
messages are records with static decode(PgReadBuffer); frontend messages are records
with encode(FrameWriter); BackendMessage/FrontendMessage are sealed interfaces with
exhaustive permits. Parsing is incremental and pull-based, so messages may straddle
network reads.

Strengths:
- Defense-in-depth against malformed length prefixes is genuinely correct.
  FrameReader.next() validates length >= 4 and length <= maxMessageLength and
  requires the full body already buffered before allocating
  (FrameReader.java:88-100). The fuzz test oversizedDeclaredLengthDoesNotAllocate
  locks it in (FuzzDecodeTest.java:67).
- Every read is bounds-checked via PgReadBuffer.require() throwing the domain
  ProtocolException, not IndexOutOfBoundsException (PgReadBuffer.java:151).
- Count-prefixed allocations are inherently bounded: DataRow/RowDescription/
  ParameterDescription/CopyFormat read counts with readUnsignedShort() (max 65535).
  The one int32-counted loop (NegotiateProtocolVersion) deliberately grows an
  ArrayList rather than pre-sizing (NegotiateProtocolVersion.java:30-36).
- Zero-copy decode hot path: DataRow columns are ByteSlice views into the payload,
  not per-column copies (DataRow.java:29).
- writeCString rejects embedded NUL rather than truncating (PgWriteBuffer.java:105).
- Forward-compat leniency where the protocol demands it (ErrorOrNotice preserves
  unknown field codes; BackendKeyData/CancelRequest keep the secret as opaque
  variable-length bytes).

Weaknesses / bugs:
- [Medium] byte[]-bearing records have broken value equality. Ten message records
  carry byte[] (or byte[][]) and none override equals/hashCode, so the generated
  record equals uses reference equality: two messages decoded from identical bytes
  are not equal, and hashCode is identity-based. Latent trap for any caller that
  compares/dedupes/keys messages. Tests sidestep it (assertArrayEquals on the
  extracted component), which is why it is invisible. Either document these as
  identity types or provide custom equals/hashCode.
- [Medium] Default facade is UNLIMITED. ProtocolDecoder()/FrameReader() default to no
  message cap (ProtocolDecoder.java:52, FrameReader.java:35); the single-allocation
  defense holds, but the accumulation buffer can grow to whatever a peer streams (a
  memory-exhaustion DoS if an attacker can transmit gigabytes before a frame
  completes). Mitigated only if core always supplies a limit. Recommend a safe
  non-zero default or requiring callers to set one.
- [Low] Encoders silently truncate over-large array counts. Bind.encode/
  FunctionCall.encode write writeShort(array.length) (Bind.java:31,36,46), and
  writeShort keeps only the low 16 bits, so > 65535 elements emit a corrupt frame
  rather than failing fast. PostgreSQL caps params at 65535, so this is a validation
  gap, not a live bug.
- [Low] Decoders do not enforce full payload consumption: a frame whose body is
  longer than the message shape decodes "successfully" (e.g. ReadyForQuery reads 1
  byte and ignores trailing bytes). Lenient-by-design but untested.
- [Low] Password material lingers in the write buffer. PasswordMessage carries the
  secret as byte[] (so the caller can zero it, per ADR-0010), but encode copies it
  into PgWriteBuffer's backing array and reset() only sets length=0 without zeroing
  (PgWriteBuffer.java:45-47). The cleartext/MD5/SASL secret persists in the buffer
  after the caller zeros its own copy. The ADR-0010 zeroing contract is incomplete at
  the buffer layer.
- [Low/theoretical] Int-overflow in FrameReader.ensureWritable fast path and in
  PgReadBuffer/ByteSlice bounds checks; only reachable with internally-validated or
  ~2 GB inputs, so effectively unreachable, but the int add precedes the long guard.
- [Nit] CommandComplete re-parses the tag on every accessor (CommandComplete.java:40);
  memoize the immutable record.

Performance: manual big-endian byte assembly avoids ByteBuffer overhead; buffers are
reusable (reset) and grow by overflow-safe doubling. The one cost is a per-frame
byte[] allocation + arraycopy in FrameReader.next() (FrameReader.java:100), which
partly defeats ByteSlice's zero-copy intent (the slice then views the copy). A
ByteSlice-into-ring-buffer design would remove it at the cost of lifetime complexity;
the current choice is simpler and safe.

Tests: ~2350 test LOC vs ~2660 main LOC. Spec-derived golden vectors, a seeded fuzz
suite asserting only ProtocolException ever escapes, a structured WireCorpus. Gaps:
record value-equality, trailing-byte rejection, > 65535 count truncation, write-side
embedded-NUL rejection, and the UNLIMITED accumulation path are all untested.

### 4.2 pg-java-core: connection, I/O, concurrency

Architecture: Transport (SocketTransport / TlsTransport / UnixSocketTransport) under
a per-connection WireChannel, driven by StartupOrchestrator and PgConnections, with
CoreConnection (957 lines) as the live session. Cancellation is out-of-band on a
fresh side connection; QueryTimers is a shared daemon scheduler for client-side query
timeouts.

Strengths:
- No synchronized anywhere in the project's own code (the only two hits are doc
  comments). All mutual exclusion uses ReentrantLock, held only around write/flush
  and released in finally - correct ADR-0001 compliance.
- Clean resource cleanup on connect/startup error paths (SocketTransport.connect
  closes on timeout and IOException; PgConnections closes the plaintext socket if TLS
  negotiation throws, and closes the transport on any startup RuntimeException).
- Cancellation is genuinely out-of-band and thread-safe (reads only immutable
  backendKeyData, opens a new side Transport), so it is safe to call while the owning
  thread is blocked in a read. Raw secret bytes are forwarded without reinterpretation
  (3.0/3.2/middleware-safe).
- Query timeout uses the out-of-band cancel on a shared scheduler, never holding a
  connection lock, so the timer cannot pin a virtual thread.
- close() is wire-careful: graceful Terminate only when not broken and not busy,
  otherwise drop the socket rather than inject Terminate mid-stream
  (CoreConnection.java:944).
- Protocol desync is fail-fast: every executor's default arm calls markBroken() and
  throws, so a desynced connection is never silently reused.

Weaknesses / bugs:
- [Medium] Write/flush failures do not mark the connection broken. The read side calls
  markBroken() on any PgException, but the write side has none: WireChannel.send ->
  SocketTransport.write throws PgConnectionException on IOException without setting
  closed or closing the socket (SocketTransport.java:80). Every executor sends before
  the guarding try/catch, so a broken-pipe write throws with broken=false,
  open=true, and transport.isOpen()=true. The connection then looks healthy and an
  external pool that trusts isBroken() will hand it back out; only isValid() (a real
  round trip) catches it. Mark broken (and ideally close the socket) on send failure.
- [Low-Medium] Residual virtual-thread pinning via JDK-internal synchronized (not
  their code): BufferedOutputStream on the TCP write path and SSLSocket's app
  streams are guarded by synchronized inside the JDK, so flush backpressure (large
  Bind params, COPY IN, a slow server) and all TLS reads/writes can pin on JDK 21-23.
  Fully mitigated on JDK 24+ (JEP 491). Plaintext reads and the Unix-socket path are
  pin-free. Decide the JDK floor: either recommend JDK 24+ for TLS/backpressure-heavy
  use, or replace BufferedOutputStream with a buffer flushed under the existing
  ReentrantLock and consider an SSLEngine-based transport.
- [Low] socketTimeout (SO_TIMEOUT) breaks the connection on long queries: it is a
  per-read inactivity timeout mapped to PgTimeoutException -> markBroken(), so any
  query whose server think-time exceeds socketTimeout permanently breaks the
  connection, not just the query. Conventional JDBC semantics, but a sharp edge vs the
  recoverable out-of-band queryTimeout. Unix sockets ignore read timeouts entirely
  (UnixSocketTransport.java:50). Document it.
- [Low] Misleading doc: SocketTransport claims close() is "used by cancellation" to
  unblock reads, but the actual cancel path never closes the main transport (it opens
  a side connection). Correct the doc, or, if cross-thread abort-by-close is intended,
  make the lifecycle flags volatile.
- [Low] Large send payloads are fully materialized (encoder.toByteArray() then one
  write), doubling large Bind/COPY-IN payloads in heap. Minor footprint note.

Concurrency verdict: locking is correct and minimal; shared mutable state is
owner-thread-confined under the documented single-threaded-per-use contract; the two
cross-thread fields (notificationHandler, transport closed) are volatile. The only
residual pinning risk is JDK-internal and version-dependent.

### 4.3 pg-java-core: query execution and the native API

Architecture: PgResultStream (the pull primitive with default forEach/map/count/
one/atMostOne adapters) over a shared PullResultStream that holds drain/error
mechanics, with SimpleQueryResultStream and ExtendedQueryResultStream subclasses.
This is genuinely PostgreSQL-shaped, not JDBC-shaped (ADR-0006 intent upheld).

Strengths:
- Real streaming, never buffers the result set; fetch-size resumption is the standard
  pgjdbc technique (bounded Execute + Flush, deferred Sync at drain), which correctly
  lets fetch-size work even in autocommit.
- Mid-stream errors surface on next(), not close() - verified against the project
  memory: next() on ErrorResponse calls failAndDrain() and throws
  (PullResultStream.java:78), while close() drains silently and discards a pending
  ErrorResponse. So consume the stream to observe a server error.
- Parameterized, not interpolated: there is no string-interpolation query API; values
  go through Bind as separate wire bytes, so SQL injection is not reachable through
  the native API. Internal SQL builders are safe too (set_config($1,...) for
  search_path/application_name; quoteIdentifier with "-doubling for savepoints).
- Broken-vs-reusable is first-class; transparent re-prepare on 0A000 after DDL is
  implemented with a search_path-sensitive cache key; transient-row safety is enforced
  at runtime (currentRow() throws unless the last next() returned true).
- COPY and LISTEN/NOTIFY are real and reasonably complete (COPY-IN close() sends
  CopyFail to abort cleanly; NOTIFY supports both poll and a virtual-thread listener).

Weaknesses / bugs:
- [High] "Auto-close when fully drained" is documented but not implemented. ADR-0005
  and the PgResultStream Javadoc promise the stream is auto-closed when fully drained,
  but next() on CommandComplete only sets resultEnded and returns false
  (PullResultStream.java:64); the connection is released only in close(). A hand-
  written while (rs.next()) loop that does not call close() leaves the connection
  permanently busy, and the next execute() throws "connection is busy". The adapters
  are safe (try-with-resources); the raw cursor is a footgun. Either implement
  auto-release on the terminal row, or correct the ADR and Javadoc to state close() is
  always required. This is the sharpest correctness/ergonomics gap in the driver.
- [Medium] QueryMode.SIMPLE is not honored for parameterized queries. QueryMode
  documents SIMPLE as inlining params via the simple protocol, but execute() never
  consults config.queryMode() on the execute path (its only use is gating the cache).
  A parameterized call under SIMPLE still issues Parse/Bind/Execute. UNNAMED_ONLY
  happens to behave; SIMPLE does not.
- [Medium] SimpleRow.getString hardcodes UTF-8 (SimpleRow.java:49), while getObject/get
  correctly use connection.codecContext().encoding(). For a non-UTF8 client_encoding
  session, getString returns mojibake while the codec path is correct. Default UTF-8
  masks it.
- [Medium] PreparedStatementCache.useCounts grows unbounded: recordUse merges into a
  plain HashMap keyed by SQL+search_path, but LRU eviction prunes entries and never
  useCounts (PreparedStatementCache.java:31). An app issuing many distinct sub-
  threshold SQL strings accumulates a useCounts entry per key forever, contradicting
  ADR-0012's memory budget.
- [Low] The public PgConnection interface is orphaned and has drifted: nothing
  implements it; CoreConnection is the real class and does not implement it. The
  interface declares execute(String, List<?>) while CoreConnection exposes
  execute(String, List<Object>) - a stricter, less ergonomic signature (List<Object>
  rejects List<String> at compile time). Reconcile: have CoreConnection implement
  PgConnection and widen the param to List<?>.
- [Low/latent] SimpleRow.getObject/get always decode FORMAT_TEXT; before binary
  codecs are activated, thread the negotiated per-column format through, or it will
  misdecode.

API verdict: coherent and misuse-resistant where it matters most (mandatory
parameterization, enforced transient-row contract, clear busy errors). The rough
edges are contract-fidelity issues (auto-close, List<Object>, the orphaned interface,
QueryMode.SIMPLE), not safety issues.

### 4.4 pg-java-core: authentication, TLS, secrets (security focus)

Summary: the security-sensitive code is well-structured and matches intent. No
Critical or High implementation flaws. The notable gaps are posture/default and
documentation drift.

Auth:
- SCRAM is not hand-rolled. ScramAuthentication drives com.ongres.scram:scram-client
  3.4 (the same library pgjdbc uses), so nonce/PBKDF2/client-proof/server-signature
  are vetted code and are actually invoked. The server signature IS verified -
  finish() throws PgAuthenticationException on a bad server-final
  (ScramAuthentication.java:76), so a wrong/malicious server fails closed.
- SCRAM channel-binding downgrade protection is correct: REQUIRE mandates TLS + present
  tls-server-end-point data + a server-advertised -PLUS mechanism, treating a missing
  PLUS offer as a downgrade and throwing (ScramAuthentication.java:103). Only
  tls-server-end-point is supported, which is correct (PostgreSQL implements only
  that). SCRAM username is correctly "*".
- require_auth is enforced before any credential is sent (StartupOrchestrator.java:69),
  including the trust/no-credential case as AuthMethod.NONE, so a forbidden method
  cannot coax even a cleartext password out of the client.
- MD5 is implemented correctly (md5(md5(password||user)||salt)), zeroes intermediates,
  and is refusable via require_auth. Cleartext is implemented and refusable; it relies
  on TLS being configured. GSSAPI/SSPI/Kerberos are decoded only, to fail cleanly with
  "unsupported authentication mechanism".

TLS:
- verify-full performs real hostname verification: setEndpointIdentificationAlgorithm
  ("HTTPS") when the mode verifies hostname (TlsContexts.java:77), with the SSLSocket
  created with the host. verify-ca validates the chain but not the hostname (correct
  PostgreSQL semantics).
- ssl=true maps to verify-full (validate cert AND hostname), not libpq's non-validating
  default for that spelling (the documented ADR-0009 divergence, ConnectionStringParser
  .java:233).
- Direct TLS (PG17+) is gated to require-or-stronger and fails closed otherwise, and
  advertises the postgresql ALPN protocol. When sslrootcert is supplied the trust
  store is built only from that file (correct: sslrootcert replaces, not augments);
  CRL is wired via PKIXBuilderParameters.setRevocationEnabled(true). SNI is on by
  default and suppressed for IP literals.

TLS findings:
- [Medium] Default posture vs ADR wording. The default is sslmode=PREFER
  (PgConnectionConfig.java:249): opportunistic TLS, no cert validation, silent
  fallback to plaintext if the server replies 'N'. ADR-0009's Decision summary says
  "validating defaults" and "Secure by default," which the implemented default
  contradicts (it does match libpq/pgjdbc norms). Reconcile: ship a stronger default,
  or change the ADR language to describe the libpq-matching PREFER default accurately.
- [Low/by-design] require, and the prefer/allow attempts, use a no-op trust manager
  that validates nothing (TlsContexts.java:57). This is the classic "encryption
  without authentication"; an active MITM is possible under require. Intentional and
  documented in ADR-0009, but it is the single biggest real-world MITM exposure and
  deserves a loud doc warning that require does NOT authenticate the server.
- [Low] channel_binding default is prefer, so an active MITM that strips -PLUS
  mechanisms causes a silent downgrade to plain SCRAM (inherent to prefer, matches
  libpq). Document prominently; steer security-sensitive users to require.
- [Low] SslMaterials.TLS_VERSIONS still lists TLSv1/TLSv1.1, reachable only if a caller
  explicitly sets minProtocolVersion to them. Consider warning or rejecting.

Secrets:
- Secret holds a char[], supports clear()/AutoCloseable, and toString() returns
  "Secret{***}". Config toString and URL redaction strip passwords; no logger statement
  references a password/secret/URL anywhere in main source. Outbound auth buffers are
  zeroed after flush (cleartext, MD5, MD5 intermediates).
- [Low] Transient plaintext residue: Secret.toUtf8Bytes() leaves the intermediate
  ByteBuffer's backing array un-zeroed; SslMaterials.decryptPkcs8 never calls
  PBEKeySpec.clearPassword() and keyManagers uses the live passphrase array without
  zeroing a derived copy.
- [Low/acknowledged] JDBC-boundary String residue: the connection-string parser stores
  the password as a plaintext String in the params map and passes a String to
  password(String) -> Secret.copyOf; the originating String and map entry cannot be
  cleared. ADR-0010 explicitly accepts this ("no promise the heap never transiently
  holds a password"). Native-API callers can use password(char[])/Secret to avoid it.

Randomness/crypto: no insecure randomness anywhere (zero java.util.Random/Math.random
in main source). SCRAM nonces are SecureRandom-backed via the library; TLS randomness
is JSSE. The only hand-written crypto is legacy MD5 auth and TlsChannelBinding, which
correctly upgrades MD5/SHA-1 cert signature algorithms to SHA-256 per RFC 5929 4.1 and
defaults unknown algorithms to SHA-256. scram-client is pinned to a current 3.4 with no
relevant advisories.

### 4.5 pg-java-jdbc (java.sql adapter)

Architecture: a thin adapter over core. PgConnection delegates autocommit/isolation/
read-only/savepoints/lifecycle straight to CoreConnection; PgStatement runs literal
SQL through the simple path; PgPreparedStatement uses the extended path with positional
binding; PgCallableStatement rewrites {call fn} to SELECT * FROM fn(...). PgResultSet
(1577 lines) wraps the pull stream for forward-only and a MaterializedResultStream for
scroll-insensitive/updatable. SqlParser (398 lines) is a real lexer (?->$n, JDBC escape
expansion, correct handling of string literals, E'...', dollar-quotes, nested block
comments, line comments).

Completeness: broad; very little is hard-unsupported. Connection is full except
setTypeMap/createArrayOf. Statement/PreparedStatement are nearly full (only
setCursorName, and Ref/Array/RowId setters, throw). ResultSet is full forward-only +
scroll-insensitive + updatable. DatabaseMetaData (1497 lines) runs real pg_catalog
queries and returns correctly-shaped empty result sets for the rest (nothing throws
SQLFeatureNotSupported there). Driver (auto-registered), DataSource,
ConnectionPoolDataSource, and XADataSource/XAResource (prepared-transaction 2PC) all
exist.

Strengths: faithful thin mapping (no reimplemented session state); robust SQL
rewriting; real catalog metadata with name resolution and negative caching; structured
SQLSTATE-class exception mapping with detail/hint chaining; generated keys via
automatic RETURNING rewrite (buffered so the connection is freed).

Weaknesses / bugs:
- [High] Query/network timeouts are not enforced. Statement.setQueryTimeout,
  Connection.setNetworkTimeout, and setMaxFieldSize store fields that no execution path
  reads (PgStatement.java:419/424, PgConnection.java:507/512). A hung query cannot be
  bounded via the standard JDBC mechanism. Core has the machinery (out-of-band
  queryTimeout); plumb it through.
- [Medium] setNull discards the SQL type (PgPreparedStatement.java:216): a bare null
  ignoring sqlType/typeName can fail with "could not determine data type of parameter"
  in ambiguous contexts (WHERE col = ?).
- [Medium] setObject(idx, x, targetSqlType[, scale]) ignores the target type
  (PgPreparedStatement.java:311): no coercion; bound as-is.
- [Medium] No multiple-result-set support: getMoreResults always returns false
  (PgStatement.java:291); only the first result of a multi-statement simple query is
  exposed.
- [Medium] CallableStatement cannot invoke PROCEDUREs: it always emits
  SELECT * FROM name(...) (PgCallableStatement.java:79), so PG11+ CALL procedures
  (escapeSyntaxCallMode=call) are unsupported. INOUT parameters are broken: inArguments
  skips any OUT-registered index, so an INOUT input value is never passed while
  outColumn still expects it.
- [Medium] Array input binding unsupported (createArrayOf and setArray both throw); array
  reads via getArray do work.
- [Low] Stale Javadoc on PgDatabaseMetaData (says catalog methods return empty "in this
  first cut" - false, they are implemented). getPrimaryKeys orders by attname rather
  than KEY_SEQ. getByte/getShort silently truncate (pgjdbc throws on out-of-range).
  appendReturning appends RETURNING * to any statement starting with "with", invalid
  for WITH ... SELECT. Generated-keys-by-column-index falls back to RETURNING *.

### 4.6 pg-java-pgjdbc-compat

A property/identity translation layer over jdbc plus a few vendor types (PGProperty,
PSQLState, PSQLException, ServerErrorMessage). It adds no protocol/executor logic
(correctly "a thin adapter, not a fork"). Single source of truth: PgPropertyMappings
backs both URL/Properties translation and the PGProperty catalog (enforced by a test),
with value translators for enum spelling and warn-once-on-drop instead of silent drops.

Weaknesses / bugs:
- [High] The PSQLException factory is never wired. PSQLException.from() and its Javadoc
  claim "the compat layer installs a factory into the pg-java JDBC layer so server
  errors surface as PSQLException," but no such wiring exists: org.postgresql.Driver
  .connect just delegates to NATIVE.connect, and PgSqlExceptions is a final class with
  no pluggable factory. Compat consumers doing catch (PSQLException) or
  getServerErrorMessage() will NEVER catch driver-thrown server errors; PSQLException
  .from() is dead code. This defeats a core compat goal. Add a pluggable SQLException
  factory hook the compat module installs, or remove the false claim.
- [Medium] The vendor-extension ring is largely absent: only org.postgresql and
  org.postgresql.util packages exist - no PGConnection, PGobject/geometric/PGInterval,
  org.postgresql.ds/xa/copy/largeobject/replication. getDriverName() is "pg-java JDBC
  driver", which breaks Hibernate/Flyway dialect autodetection. For the drop-in goal,
  prioritize PGConnection, PGobject round-trip, org.postgresql.ds.PGSimpleDataSource,
  and a pgjdbc-shaped driver name.

---

## 5. Cross-cutting: security posture

Implementation security is good; the gaps are posture and documentation:

1. [Medium] Default sslmode=PREFER and channel_binding=prefer give an out-of-box
   posture that is encrypt-opportunistic and non-authenticating, contradicting
   ADR-0009's "secure by default" wording. Reconcile code and doc (Section 4.4).
2. [Medium] protocol UNLIMITED default allows accumulation-buffer DoS unless core sets a
   cap (Section 4.1). Confirm core always supplies a limit, or set a safe default.
3. [Low] require encrypts but does not authenticate; document the MITM exposure loudly.
4. [Low] Secret residue in transient buffers (Sections 4.1, 4.4); tighten zeroing.
5. [Positive] No injection surface in the native API (mandatory parameterization). No
   insecure randomness. Server-signature verification and channel-binding downgrade
   protection are correct. No hardcoded credentials.

Net: no Critical/High exploitable implementation bug was found. The work is to align
defaults and docs, cap the protocol accumulation buffer, and finish the secret-zeroing
hygiene.

---

## 6. Cross-cutting: performance and concurrency

Strengths: zero-copy DataRow decode (ByteSlice views); manual big-endian assembly that
avoids ByteBuffer overhead; reusable, overflow-safe-growing buffers; pull-first
streaming that bounds memory by row size rather than result-set size; out-of-band
cancellation/timeout that never holds a connection lock.

Performance opportunities (none are hot bugs):
1. FrameReader.next() allocates+copies a byte[] per frame, partly defeating ByteSlice
   zero-copy (Section 4.1). Highest-volume path; a ring-buffer slice design would help.
2. WireChannel.send materializes the whole batch via toByteArray() before one write,
   doubling large Bind/COPY-IN payloads in heap (Section 4.2).
3. CommandComplete re-parses its tag on each accessor (Section 4.1).
4. Binary result format is largely unimplemented (SimpleRow always decodes text); once
   enabled it will improve decode throughput for numeric/temporal types, but the row
   decoder must first thread the negotiated per-column format through (Section 4.3).

Concurrency/virtual-thread verdict: the project's own non-pinning discipline is real
and correct - no synchronized across I/O, ReentrantLock only around write/flush,
shared state owner-thread-confined, cross-thread fields volatile. The one residual
pinning risk is JDK-internal synchronized inside BufferedOutputStream and SSLSocket on
JDK 21-23 (resolved by JEP 491 on JDK 24+). Decide the JDK floor and either recommend
24+ for TLS/backpressure-heavy use or replace BufferedOutputStream / move to an
SSLEngine transport. The ADR-0001 non-pinning CI test (C24.2) is not yet committed, so
the core claim is currently asserted, not verified.

Layering deviation (6.4): jdbc imports protocol directly (Oids, TransactionStatus) via
core leaking protocol.message.TransactionStatus from CoreConnection.transactionStatus().
Have core own/re-export these so jdbc need not require the protocol module.

---

## 7. Dependencies and licensing

- pg-java-protocol: zero runtime dependencies (verified). Only junit at test scope.
- pg-java-core: pg-java-protocol + com.ongres.scram:scram-client 3.4 (four ongres jars,
  all BSD-2-Clause, single vendor) + org.slf4j:slf4j-api 2.0.17 (MIT, API only, no
  binding). NOT zero-dep by design; AGENTS.md "ideally zero for core" is aspirational,
  and the true zero-dep guarantee lives only in protocol. Test scope adds testcontainers
  and slf4j-simple.
- pg-java-jdbc: pg-java-core only (does not directly declare slf4j-api despite logging
  through core - worth adding for clarity).
- pg-java-pgjdbc-compat: pg-java-jdbc + slf4j-api.
- pg-java-coverage: build-only aggregator depending on all four.

License: all runtime deps are PostgreSQL-License-compatible (BSD-2-Clause + MIT),
documented in docs/dependencies.md as the C0.7 gate. scram-client's POM excludes
org.jetbrains:annotations so it does not leak transitively. Versions are current as of
the June 2026 timeframe. BOMs (junit, testcontainers) keep dependencyConvergence
satisfiable. No concerning or outdated runtime deps.

---

## 8. Testing and quality tooling

Strategy (ADR-0003) is implemented, not just documented, and is best-in-class for the
domain:
1. Ground-truth golden fixtures in pg-java-protocol/src/test/resources/wire-corpus/
   (manifest + provenance README + frontend/backend/malformed .hex), hand-derived from
   the spec and deliberately independent of the module's own encoder, so a codec bug
   cannot agree with itself.
2. Seeded deterministic fuzzing (FuzzDecodeTest: seeds 1-20, 2000 iters each + per-type
   payloads) asserting malformed input only ever yields ProtocolException, bounded 8192
   cap, no hang. No dedicated property-testing dependency, by choice.
3. In-memory programmable mock server (MockServer/ScriptedTransport) for Docker-free
   auth/protocol-violation orchestration testing.
4. Broad integration matrix: 76 core IT classes (every type family, COPY text/csv/binary,
   transactions/savepoints, statement caching, TLS incl. direct TLS, channel-binding
   modes, MD5, LISTEN/NOTIFY, cursors, cancellation/timeout, backend-termination
   resilience) + 6 PgBouncer transaction-pooling ITs (private Docker network,
   postgres-backend + PgBouncer, SCRAM). Shared single container per JVM keeps it fast;
   plain mvn test is unit-only and Docker-free.

Gaps:
- [High] No CI exists (no .github/workflows). Everything ADR-0003 promises "in CI" - the
  PG 14-18 matrix, the PgBouncer job, the non-pinning load test, the differential test
  vs libpq/pgjdbc - is currently manual/local. Biggest maturity gap; the matrix is
  nearly free code-wise (parameterized by pg.it.image) but is not automated.
- [Medium] ASCII-only policy is enforced only by a manual grep; the pom comment claims
  "gated separately in CI" but there is no CI and Spotless has no forbidden-characters
  step. Make it real (a Spotless custom step or a CI grep gate).
- [Medium] Coverage is measured but not gated (JaCoCo has no check goal/thresholds; C24.4
  open).
- [Medium] No static analysis (no ErrorProne/SpotBugs/NullAway/Checkstyle/PMD) despite
  strong nullability/immutability ambitions in the ADRs.
- [Medium] JDBC and pgjdbc-compat have unit tests only; the IT suite is entirely
  core-level. The JDBC layer is the MVP's user-facing surface and needs end-to-end (and
  pooler) coverage. The PgConnectionPoolDataSource/PgPooledConnection/compat driver have
  no end-to-end pooler tests.
- No reproducible-build config (no project.build.outputTimestamp; C24.8 open).
- The ADR-0001 non-pinning test (C24.2) is not committed, so the central virtual-thread
  claim is unverified.

Build setup is otherwise disciplined: pinned plugins, maven-enforcer (Java 21 floor,
dependencyConvergence, banDuplicatePomDependencyVersions, reactorModuleConvergence),
Spotless (palantirJavaFormat) gated at verify, JaCoCo unit+integration+aggregate,
Failsafe behind an integration-tests profile, JPMS module-info per module, and a neat
real-world docker-java api.version=1.41 workaround in the profile.

---

## 9. Style

Formatting is enforced by Spotless (palantir-java-format, 4-space) at verify;
.editorconfig codifies UTF-8/LF/final-newline/no-trailing-whitespace. The ASCII-only
policy holds in practice (a repo-wide non-ASCII grep over .java is clean) but is
manually enforced. The code reads cleanly and consistently: modern Java 21 idioms
(records, sealed types, pattern switch, var, text blocks), comments explain the why and
tie decisions to ADRs, naming reads naturally for PostgreSQL users. The documentation
(13 ADRs + the atomic-commit master plan) is a genuine asset and a model for other
projects.

---

## 10. Consolidated findings (by severity)

High:
- H1 Pull stream is not auto-closed on full drain; raw cursor leaves the connection
  busy (core query layer; PullResultStream.java:64). Contract-fidelity/ergonomics.
- H2 JDBC query/network timeouts are stored but never enforced (PgStatement.java:419,
  PgConnection.java:507). Standard JDBC timeout mechanism is a no-op.
- H3 Compat PSQLException factory is never wired; catch (PSQLException) never catches
  driver server errors (PSQLException.java:14; Driver.java:115). Dead code; defeats a
  compat goal.
- H4 No CI; ADR-0003's promised matrix/PgBouncer/non-pinning/differential guarantees
  run only locally.

Medium:
- M1 protocol byte[]-record value equality is broken (10 records). Latent.
- M2 protocol default UNLIMITED accumulation buffer -> DoS unless core caps it.
- M3 core write/flush failure does not mark the connection broken; isBroken()
  untrustworthy after a broken pipe (SocketTransport.java:80).
- M4 QueryMode.SIMPLE not honored for parameterized queries.
- M5 SimpleRow.getString hardcodes UTF-8, ignoring client_encoding.
- M6 PreparedStatementCache.useCounts grows unbounded.
- M7 Default sslmode=PREFER / channel_binding=prefer vs ADR-0009 "secure by default".
- M8 JDBC setNull/setObject(targetSqlType) discard type; no multiple result sets;
  CallableStatement cannot CALL procedures and breaks INOUT; array input unsupported.
- M9 ASCII gate, coverage gate, and static analysis are all absent; JDBC/compat lack
  integration tests.

Low / Info: residual virtual-thread pinning on JDK 21-23 (JDK-internal synchronized);
socketTimeout breaks the connection on long queries; misleading SocketTransport
close() doc; secret residue in transient buffers; encoder >65535 count truncation;
decoders ignore trailing payload bytes; orphaned PgConnection interface and
List<Object> param; jdbc->protocol layering deviation; stale PgDatabaseMetaData
Javadoc; getPrimaryKeys ordering; numeric narrowing; getDriverName breaks dialect
autodetection; missing pgjdbc vendor ring; no reproducible-build config; stale README
status and roadmap checkboxes.

---

## 11. Prioritized recommendations

Tier 1 - correctness and contract fidelity (do first):
1. Resolve H1: implement auto-release on the terminal row, or correct ADR-0005 and the
   Javadoc to state close() is always required. This is the sharpest gap.
2. Resolve H2: plumb setQueryTimeout/setNetworkTimeout into core's out-of-band timeout
   (and honor maxFieldSize), or document them as unsupported instead of silently
   ignoring.
3. Resolve M3: mark the connection broken (and close the socket) on write/flush failure
   so isBroken() is trustworthy for external pools.
4. Resolve H3: wire the compat SQLException factory so server errors surface as
   PSQLException with ServerErrorMessage, or remove the false claim.
5. Fix M5 (getString encoding), M6 (useCounts leak), and M4 (QueryMode.SIMPLE), and
   propagate parameter type on setNull/setObject(targetSqlType) (M8).

Tier 2 - security posture and hardening:
6. Reconcile ADR-0009 with the actual default (M7): ship a stronger default sslmode or
   correct the "secure by default" wording; loudly document that require does not
   authenticate, and steer security-sensitive users to verify-full + channel_binding=
   require.
7. Give the protocol facade a safe non-zero default message cap, or confirm core always
   supplies one (M2).
8. Finish secret zeroing (Secret.toUtf8Bytes, PBEKeySpec.clearPassword, derived
   key-password copies).
9. Address M1: document the byte[] records as identity types or add equals/hashCode.

Tier 3 - maturity and tooling (unlocks the "best" claim):
10. Add CI (H4): unit on push/PR; an integration matrix across pg.it.image = postgres
    14-18 plus the PgBouncer job; commit the -Djdk.tracePinnedThreads non-pinning test
    (C24.2) so ADR-0001's central claim is verified.
11. Make the ASCII policy a real gate; add JaCoCo coverage thresholds (C24.4); introduce
    ErrorProne + NullAway (the codebase is small enough to adopt cleanly now).
12. Add JDBC-layer and pooler integration tests (drive PgConnectionPoolDataSource and
    org.postgresql.Driver through PgBouncer), since the JDBC surface is the MVP's
    user-facing layer and currently has only unit coverage.
13. Resolve the jdbc->protocol layering deviation by having core own/re-export the
    transaction-status and OID abstractions.
14. Set project.build.outputTimestamp for reproducible artifacts ahead of any release.

Tier 4 - performance (after correctness):
15. Remove the per-frame copy in FrameReader (ring-buffer ByteSlice) and avoid the full
    toByteArray() materialization in WireChannel.send for large payloads; memoize
    CommandComplete; activate binary result format (threading per-column format through
    SimpleRow). Pair these with the JMH-vs-pgjdbc benchmarks (C24.1) so they are
    measured, not assumed.

Tier 5 - drop-in and docs:
16. Update the README status and reconcile the roadmap checkboxes (C0.6-C0.8).
17. For the pgjdbc drop-in goal, prioritize PGConnection, PGobject round-trip,
    org.postgresql.ds.PGSimpleDataSource, and a pgjdbc-shaped getDriverName().

---

## 12. Conclusion

pg-java is a well-architected, carefully documented, and impressively complete driver
for its age. The fundamentals that are hardest to retrofit - the I/O/concurrency model,
the strict layering, the zero-dependency protocol core, the secret-handling boundary,
the pull-first streaming model, and the test infrastructure - are already right. The
security implementation is sound, with no Critical or High exploitable flaw found.

The gap between the current state and "secure, fast, and the best" is concentrated in
a short list: a few contract-fidelity bugs where code and docs disagree (auto-close,
JDBC timeouts, the compat exception factory), the alignment of TLS defaults with the
ADR's "secure by default" promise, and the project-level maturity items (CI, coverage
and static-analysis gates, JDBC-layer and pooler ITs, the committed non-pinning test).
None of these are deep design problems; all are tractable and most are already on the
roadmap. Working Tier 1 and Tier 2 above would close the substantive correctness and
security gaps; Tier 3 would let the project credibly back its quality claims with
automation rather than assertion.
