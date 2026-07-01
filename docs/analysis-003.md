# pg-java: Deep-Dive Analysis (round 3)

Status: review snapshot as of 2026-07-01 (branch master, HEAD `c2d9189`).
Scope and emphasis: **security and correctness first, then concrete performance
gains**, per the review request. This round goes deepest on (a) the newly-added
runtime credential-provider feature (commits `a3cb321..6002d91`) and the wider
auth/TLS/secret surface, and (b) an end-to-end hot-path performance trace.

Method: read the actual source across `pg-java-protocol`, `pg-java-core`,
`pg-java-jdbc`, and `pg-java-pgjdbc-compat`, traced the credential-provider diff
line by line, traced the read/write hot paths socket-to-Row and message-to-socket,
and verified the headline findings directly (not from the earlier reports). All text
is plain ASCII with file:line references.

**Coverage caveat (read this).** This round's deep passes concentrated on the
security/auth surface and on performance. The protocol codec internals, the
transport/concurrency layer, and the JDBC/`SqlParser` correctness surface did **not**
get a fresh line-by-line deep pass in this round; findings for those areas below are
carried from the earlier evidence-based reconciliation audit and `docs/analysis.md` /
`docs/analysis-002.md`, with current status re-verified where noted. They are flagged
`[carried]`. Treat the absence of new findings there as "not re-examined this round,"
not "clean."

---

## 1. Executive summary

The driver's fundamentals remain strong (see rounds 1-2). Round 3's material new
result is that **the credential-provider feature introduced a High-severity secret-
handling regression**: refactoring `StandardAuthenticator` to always mint a driver-
owned `Secret` created a copy of the password (or a provider-minted bearer token,
e.g. an AWS RDS IAM token) that is zeroed **only on the SCRAM success path**. On a
failed SCRAM login -- the wrong-password case, which is attacker-triggerable -- the
secret is left un-zeroed on the heap. This is a regression: before the feature, SCRAM
read the caller-owned config secret directly and made no driver copy to leak.

The same feature added a reflective class-loading path (`authenticationPluginClassName`)
that is honored from the URL query string and runs the named class's static
initializer and constructor before checking its type -- an arbitrary-class-
instantiation gadget where connection strings can be influenced by untrusted input.

On correctness, the standout is a **codec-registry type collision that silently
mis-binds range (and blocks array) parameters**: all range codecs register under
`PgRange.class`, and the registry keeps only the first, so every range parameter is
encoded as an `int4range`.

On performance, the highest-value gains are: JDBC batch executes one full round-trip
per row (no pipelining -- the biggest real-world gap vs pgjdbc), a `CodecContext` is
allocated on every single column access, and the read path copies every frame's bytes
before decode. A cluster of smaller, low-risk wins is also enumerated.

None of the five security issues from rounds 1-2 that were policy/posture (weak TLS
defaults, no-op trust manager, incomplete secret zeroing) have been closed; they are
re-verified as still-present and now compounded by the bearer-token use case.

---

## 2. Consolidated findings by severity

Security (S), Correctness (C), Performance (P). "NEW" = surfaced this round.

| ID | Sev | Area | One-line |
| --- | --- | --- | --- |
| S1 | ~~High~~ RESOLVED | NEW | SCRAM-resolved secret (password / IAM token) not zeroed on failed-auth paths -- fixed by the N2.8 `Authenticator.cleanup()` hook |
| S2 | ~~Med~~ RESOLVED | NEW | `ScramAuthentication.begin` leaks the secret if it throws before returning -- fixed with N2.8 (begin releases the secret on its throw paths) |
| S3 | Med | NEW | `authenticationPluginClassName` reflective load runs class init/ctor before type check, honored from URL |
| S4 | Med | NEW | Provider bearer tokens exposed by the unchanged weak default TLS posture |
| S5 | ~~Low~~ RESOLVED | NEW | MD5 concat buffer (password\|\|username) left un-zeroed -- fixed with N2.8 |
| S6 | Low | NEW | pgjdbc adapter only normalizes `PSQLException`, not other throwables |
| C1 | ~~High~~ RESOLVED | NEW | Codec-registry collision: range params mis-encoded as int4range; array params unresolved -- fixed by the N3.1 element-type-keyed codec resolution |
| C2 | High | [carried] | JDBC `setQueryTimeout`/`setNetworkTimeout`/`maxFieldSize` stored but never enforced |
| C3 | High | [carried] | Compat `PSQLException.from` is dead code; server errors never surface as `PSQLException` |
| C4 | Med | [carried] | `getMoreResults` always false; `setNull`/`setObject(targetSqlType)` drop the type |
| P1 | High | NEW | Batch = one full round-trip per row (no pipelining) |
| P2 | High | NEW | `CodecContext` allocated on every column access |
| P3 | High | NEW | Per-frame `byte[]` allocation + copy in `FrameReader.next` |
| P4 | High* | NEW | All numeric/temporal values decode via text (String + parse), not binary |
| P5 | Med | NEW | `WireChannel.send` allocates an encoder per call and copies the whole payload |
| P6 | Med | NEW | COPY-IN flushes a syscall and double-copies per `write()` chunk |
| P7-P11 | Low-Med | NEW | Double temporal decode; O(n) column-name lookup; per-execute key rebuild; `oids()` clone; `CommandComplete` re-parse |

S-prior (re-verified still present): weak defaults `sslmode/channel_binding=prefer`,
`require_auth=null`; no-op trust manager for `require`/`prefer`/`allow`;
`Secret.toUtf8Bytes` un-zeroed intermediate; `PBEKeySpec` never cleared;
`TLSv1`/`TLSv1.1` still selectable.

---

## 3. Security findings

### S1 -- [RESOLVED after this snapshot] SCRAM-resolved secret is not zeroed on the auth-failure paths

**Status update:** fixed (roadmap N2.8). An `Authenticator.cleanup()` hook is now called
from `StartupOrchestrator.run()` in a `finally` around the whole handshake, zeroing the
driver-owned SCRAM secret on every exit (success and failure); `ScramAuthentication.begin`
releases the secret on its throw paths (S2), and the MD5 concat buffer is zeroed (S5). The
description below is retained for the record.

Files: `pg-java-core/.../auth/StandardAuthenticator.java:139` (and `:45-46`),
`pg-java-core/.../auth/ScramAuthentication.java:33-36, 63, 78-86`,
`pg-java-core/.../StartupOrchestrator.java` (the `ErrorResponse` arm).

The credential-provider refactor changed `resolveSecret` to **always return a fresh
driver-owned `Secret`** -- even the non-provider branch now clones the configured
password: `return configured == null ? null : Secret.of(configured.chars());`
(StandardAuthenticator.java:139). For cleartext and MD5 this is safe: those callers
use `try (Secret ...)` so the copy is closed on every path. For SCRAM the secret
escapes into a field on `ScramAuthentication` (`:33-36`), and **the only place it is
closed is `finish()`** (`:84`, in a `finally`).

`finish()` runs only when the exchange reaches `AuthenticationSASLFinal`. It does not
run when the server rejects the credentials and sends `ErrorResponse` after client-
first/client-final -- i.e. **the wrong-password case** -- because `StartupOrchestrator.run()`
throws out of the loop on `ErrorResponse` and never calls the authenticator again. It
also does not run if `continueExchange` throws on a malformed server-first message.

Impact: on every failed SCRAM login the driver-owned copy of the password -- or, with
a credential provider, a **short-lived bearer token (AWS RDS IAM)** -- is left un-zeroed
on the heap until GC. Failed logins are attacker-triggerable, and bearer tokens are
exactly the secret this feature exists to handle. This violates the ADR-0010 promise
asserted in the class's own Javadoc ("zeroed once the exchange completes"). It is a
**regression**: pre-feature, SCRAM read the caller-owned `config.password()` directly
and created no driver copy.

Fix: add a cleanup hook to `Authenticator` (e.g. `default void close() {}`), have
`StandardAuthenticator` implement it to zero any in-flight SCRAM secret, and call it
from `StartupOrchestrator.run()` in a `finally` around the whole handshake (success
and failure).

### S2 -- [MED, NEW] `ScramAuthentication.begin` leaks the secret on its own throw paths

File: `pg-java-core/.../auth/ScramAuthentication.java:43-64`.

`begin` takes ownership of the `Secret` at entry but can throw before it constructs
the `ScramAuthentication` holder that S1's cleanup hook would later close:
`decideChannelBinding` under `channelBinding=require` (`:99-112`), `nonPlus` when only
`-PLUS` mechanisms are offered (`:121-124`), `ScramClient...build()`, or the initial
`exchange.send`. On any of these the holder is never assigned, so the secret is
unreferenced and leaks even with the S1 fix in place.

Fix: `try { ... } catch (RuntimeException e) { password.close(); throw e; }` around
`begin`'s body so ownership is released on its own failure.

### S3 -- [MED, NEW] Reflective provider loading runs class init + ctor before the type check, and is honored from the URL

Files: `pg-java-jdbc/.../jdbc/PgDriver.java` (`loadAuthenticationProvider`,
`authenticationPluginClassName`, `queryParam`), mirrored in
`pg-java-pgjdbc-compat/.../org/postgresql/AuthenticationPlugins.java:28-51` and
`.../org/postgresql/Driver.java` (`rawProperty(url, info, ...)`).

`Class.forName(name).getDeclaredConstructor().newInstance()` **initializes the named
class (its static initializer) and runs its no-arg constructor before** the
`instanceof AuthenticationProvider` check. The class name is read from **both the URL
query string and the `Properties`**. So naming any class on the classpath -- not just
a provider -- executes its static init and constructor, pre-authentication, at connect
time. Where a JDBC URL or connection properties can be influenced by untrusted input
(multi-tenant passthrough, config injection), this is an arbitrary-class-instantiation
/ static-initializer-execution gadget.

Error handling is otherwise sound: `ClassNotFound` / `NoSuchMethod` / `ReflectiveOperation`
map to clear `SQLException`s, and a throwing/malicious provider aborts the connect.

Fix: do not accept `authenticationPluginClassName` from the URL query string (only from
programmatically-set `Properties`); load with `Class.forName(name, false, loader)` and
verify assignability to `AuthenticationProvider` **before** instantiating; document the
property as trusted-equivalent-to-code.

### S4 -- [MED, NEW] Provider bearer tokens are exposed by the unchanged weak default TLS posture

Files: `StandardAuthenticator.java` (`resolveSecret` passes `context.isTls()`),
defaults in `PgConnectionConfig.java:247,250`, fallback in `PgConnections.java:236`.

The provider exists for bearer tokens, which are more dangerous to leak than a reusable
password handed to an honest server. The driver passes `context.isTls()` so a careful
provider can refuse over plaintext, but nothing forces it: with the default
`sslmode=prefer` the connection silently falls back to plaintext, and even over TLS the
`require`/`prefer` modes use a no-op trust manager (S-prior), so a MITM terminating TLS
harvests the token. This compounds prior finding M7.

Fix: document that providers must inspect `context.isTls()` and reject when false;
consider a stronger default (or a connect-time warning) when a provider is configured.

### S5 -- [LOW, NEW] MD5 concatenation buffer holding the cleartext password is never zeroed

File: `pg-java-core/.../auth/Md5Authentication.java:23-26, 39-50`.

`encode` computes `md5Hex(concat(password, username))`. `concat` allocates a buffer
containing the raw password bytes; `md5Hex` digests it but never zeroes it, even though
the method zeroes its other intermediates. That buffer (cleartext password || username)
survives un-zeroed until GC, contradicting the class's "intermediates are zeroed" claim.
Lower impact than S1 (MD5 is deprecated, intermediate only). Fix: zero the `concat`
result after `md5Hex` returns.

### S6 -- [LOW, NEW] pgjdbc adapter only normalizes `PSQLException`

File: `pg-java-pgjdbc-compat/.../AuthenticationPlugins.java:55-61`.

The adapter wraps only `PSQLException`; any other `RuntimeException` from a plugin
propagates unwrapped. It still aborts the connect safely (no secret minted yet), so this
is cosmetic. (Also: `requestType` maps `GSS`/`SSPI`, but `StandardAuthenticator.handle`
throws for those before consulting the provider, so those arms are dead -- harmless.)

### Security positives verified this round (no action)

- `require_auth` gates the mechanism in the orchestrator **before** `authenticator.handle`,
  so a provider can never be invoked for a forbidden mechanism (defense-in-depth holds).
- `AuthenticationContext` is client-authoritative: `host`/`port` are the per-attempt
  failover target, `user`/`database` from config, `method` from the actual request,
  `isTls` from the live channel -- none server-spoofable, correct for IAM signing.
- SCRAM server-signature verification is invoked (`ScramAuthentication.finish` ->
  `client.serverFinalMessage`), throwing on mismatch.

### S-prior -- re-verified still present (posture/hygiene, from rounds 1-2)

- Weak default posture: `sslMode=PREFER`, `channelBinding=PREFER` (`PgConnectionConfig.java:247,250`),
  `requireAuth=null`. A `prefer` MITM can strip the `-PLUS` offer and fall back to plaintext.
- `require`/`prefer`/`allow` use a no-op trust manager (`TlsContexts.java:57-65, 101-116`):
  encryption without authentication.
- `Secret.toUtf8Bytes` leaves the intermediate `ByteBuffer` backing array un-zeroed
  (`Secret.java:53-59`) -- affects cleartext and MD5 sends.
- `SslMaterials.decryptPkcs8` never calls `PBEKeySpec.clearPassword()` (`SslMaterials.java:181-190`).
- `TLS_VERSIONS` still lists `TLSv1`/`TLSv1.1` (`SslMaterials.java:47`) -- selectable via
  `minProtocolVersion`.

---

## 4. Correctness findings

### C1 -- [RESOLVED after this snapshot] Codec-registry type collision mis-binds range parameters (and blocks arrays)

**Status update:** fixed by the N3.1 work (`registerRangeForElement` /
`registerArrayForElement` key range and array codecs by their **element** type, and
`ParameterEncoder` resolves ranges/arrays by element rather than by the erased
`PgRange`/`List` class). The analysis below describes the bug as it stood at the
snapshot commit; it is retained for the record. No action needed.

Files: `pg-java-core/.../codec/CodecRegistry.java:21-25` (`register` -> `byType.putIfAbsent`),
`:54-55` (`forType`); `pg-java-core/.../codec/RangeCodecs.java:23-35, 44-48`
(`RangeCodec extends AbstractCodec<PgRange>` with `super(PgRange.class, oid)`);
`pg-java-core/.../codec/ArrayCodecs.java:25+`; `pg-java-core/.../ParameterEncoder.java:49-52`.

`CodecRegistry.register` stores codecs in `byType` keyed by `codec.javaType()` using
`putIfAbsent` -- so for any Java type, **only the first-registered codec wins**. Every
`RangeCodec` declares `javaType == PgRange.class` (RangeCodecs.java:48), and they are
registered `int4range, int8range, numrange, daterange, tsrange, tstzrange` in that order.
`ParameterEncoder` resolves a parameter via `registry.forType(parameter.getClass())`
(ParameterEncoder.java:49), which for any `PgRange` returns the **int4range** codec.

Impact: binding a `daterange`/`tstzrange`/`numrange`/etc. parameter encodes it with
int4range element semantics and OID -- wrong wire bytes / wrong type sent to the server,
a silent data-corruption or server-side type-error bug. Multirange collides the same way
on its Java type.

Arrays are broken by the same mechanism plus a second issue: the array codecs share a
single Java type (`List`), but `ParameterEncoder` looks up by the parameter's **concrete**
class (`ArrayList.class`, etc.), which does not match the registered `List.class` key, so
array parameter binding does not resolve a codec at all. (At the JDBC layer this is moot
today because `setArray`/`createArrayOf` throw `SQLFeatureNotSupportedException`.)

Fix: resolve parameter codecs by target OID (from the statement's `ParameterDescription`
or an explicit type) rather than by Java class; or key range/array codecs by a compound
(Java type + element OID) and resolve with the intended element type; or have the encoder
walk assignable types. This must be fixed before range/array parameter binding (roadmap
N3.1) can be correct.

### C2 -- [HIGH, carried, re-verified] JDBC timeouts and `maxFieldSize` stored but never enforced

Files: `pg-java-jdbc/.../PgStatement.java` (`setQueryTimeout`, `setMaxFieldSize` write
fields only their getters read), `pg-java-jdbc/.../PgConnection.java` (`setNetworkTimeout`
writes a field only its getter reads).

`Statement.setQueryTimeout` is never threaded into `core.execute` (core's query timeout
comes only from `config.queryTimeout()`); `setMaxFieldSize` never truncates in
`PgResultSet`; `setNetworkTimeout` is never applied to the socket. None throw
`SQLFeatureNotSupported`, so this is the "silently ignored" anti-pattern: a hung query
cannot be bounded via the standard JDBC mechanism. Core already has the out-of-band
timeout machinery; plumb the statement setter through it. (Roadmap N1.2.)

### C3 -- [HIGH, carried, re-verified] Compat `PSQLException` factory is dead code

Files: `pg-java-pgjdbc-compat/.../util/PSQLException.java` (`from(PgException)` referenced
only by its own declaration), `pg-java-jdbc/.../PgSqlExceptions.java` (hard-codes
`java.sql.*` subtypes; never produces `PSQLException`/`ServerErrorMessage`).

`org.postgresql.Driver.connect` just delegates to the native driver; there is no factory
seam, so compat consumers doing `catch (PSQLException)` or `getServerErrorMessage()` never
catch driver-thrown server errors. Defeats a stated compat goal. Fix: a pluggable
`SQLException` factory the compat module installs into the JDBC layer. (Roadmap N4.1.)

### C4 -- [MED, carried] Multiple-result and parameter-typing gaps

`getMoreResults` always returns false (only the first result of a multi-statement query
is exposed); `setNull(idx, sqlType)` discards the type; `setObject(idx, x, targetSqlType)`
ignores the target type. These can fail as "could not determine data type of parameter" in
ambiguous contexts and break multi-result callers. (Roadmap N3.4/N3.7.)

Note: several correctness items from rounds 1-2 are **now fixed** -- see section 6.

---

## 5. Performance findings (prioritized)

Traced socket -> `FrameReader` -> `ProtocolDecoder` -> `DataRow`/`ByteSlice` -> codec ->
Row on read, and message encode -> `PgWriteBuffer` -> `WireChannel` -> transport on write.
Impacts are relative to a pgjdbc baseline. Land each behind the JMH-vs-pgjdbc harness
(roadmap C24.1); P3 and P4 in particular trade correctness headroom for speed.

### Tier 1 (highest impact)

**P1 -- [HIGH] JDBC `executeBatch` is one full round-trip per row.**
`pg-java-jdbc/.../PgPreparedStatement.java:500-521` loops `execute()` per entry; each
lands in `CoreConnection.executePreparedInternal` sending `Bind/Describe/Execute/Sync`
(`CoreConnection.java:282-304`) and **blocking** to `ReadyForQuery` before the next. An
N-row batch costs N server round-trips -- on a 1ms link, 10k rows ~= 10s of pure latency.
This is the single biggest real-world gap vs pgjdbc (which pipelines many Bind/Execute
with one trailing Sync). Fix: a core pipelined-batch path (send all, one Sync, read all
acks; drop the redundant per-row Describe). Risk: High -- must preserve
`BatchUpdateException` semantics and bound the in-flight window against TCP-buffer
deadlock. Benchmark-gate.

**P2 -- [HIGH] `CodecContext` allocated on every column access.**
`CoreConnection.java:906-908` returns `new CodecContext(...)` per call, hit by every
`SimpleRow.getString/getObject/get`. An N-row x M-col scan allocates up to N*M context
records -- pure garbage on the hottest path. The context changes only when a
`ParameterStatus` (client_encoding / integer_datetimes) arrives. Fix: cache one
`CodecContext` field, rebuilt in `applyParameterStatus` (`:810`). Risk: Low. Trivial,
pure win -- do first.

**P3 -- [HIGH, correctness-sensitive] Per-frame `byte[]` allocation + copy in `FrameReader.next`.**
`FrameReader.java:100-101` (`new byte[payloadLength]` + `System.arraycopy`), on top of the
feed-time compaction copy (`:62`). Every DataRow is copied an extra time before decode, so
`ByteSlice`'s zero-copy only avoids a copy *within* the already-copied payload. Fix: view
directly into the accumulation buffer via (array, offset, length); retain only the trailing
partial frame. Risk: High -- slices then alias the shared buffer (valid only until the next
`feed`); safe under the ADR-0005 transient-row contract but `MaterializedResultStream` and
any retained value must copy out first. Do last, benchmark + fuzz gated.

### Tier 2

**P4 -- [HIGH strategically] Numeric/temporal values decode via text (String + parse).**
`AbstractCodec.decode` builds a `String` then parses; `ResultFormatPolicy` is hardwired to
`TEXT` (`CoreConnection.java:64`) and `SimpleRow` hardcodes `FORMAT_TEXT`. Each `int4` =
String alloc + UTF-8 decode + `parseInt` vs a zero-alloc 4-byte read in binary; numeric/
timestamp text parses are much heavier. The machinery is half-present (`ResultFormatPolicy.forColumns`,
`Codec.preferredFormat()`); needs `decodeBinary` impls and threading the negotiated per-column
format from `RowDescription`. Risk: Medium-High (binary is version/`integer_datetimes`-
sensitive; keep text fallback). Roll out per-type, benchmark-gated. (Roadmap N3.2.)

**P5 -- [MED] `WireChannel.send` allocates an encoder per call and copies the whole payload.**
`WireChannel.java:29-34`: `new ProtocolEncoder()` each call, then `transport.write(encoder.toByteArray())`
makes a second full copy. Doubles large Bind/COPY-IN payloads in heap; allocation churn for
tiny queries. Fix: keep a per-channel encoder and `reset()` it; expose backing array+length
and `transport.write(array, 0, len)`. Risk: Low (single-threaded per connection). Caveat:
zero the reused buffer on reset for auth messages (ADR-0010), or keep auth on a throwaway
encoder.

**P6 -- [MED] COPY-IN flushes a syscall and double-copies per `write()` chunk.**
`PgCopyInStream.write` -> `channel.send(new CopyData(chunk))` -> encode-copy + `toByteArray`-copy
+ write + `flush()` per caller chunk. Small-row COPY becomes syscall-bound. Fix: coalesce into
the buffered output, flush on a size threshold and at `done()`. Risk: Low-Medium (must flush
before reading the response and on `fail`/`close`).

### Tier 3 (smaller, mostly safe)

- **P7 [MED]** JDBC temporal getters decode twice: `PgResultSet.java:307,312,317` call
  `toX(row.getObject(col), row.getString(col))` -- a full codec decode plus a String decode of
  the same bytes. Decode once.
- **P8 [MED]** Column lookup by name is an O(cols) `equalsIgnoreCase` scan
  (`SimpleRowMetadata.indexOf`); build a case-insensitive name->index map once per metadata.
- **P9 [LOW-MED]** Prepared-statement reuse rebuilds the cache-key string every execute
  (`CoreConnection.java:209`, `sql + '\0' + search_path`); cache it on the JDBC statement,
  invalidate on search_path change.
- **P10 [LOW]** `AbstractCodec.oids()` clones its array per call (`:30-32`), hit per parameter
  in `ParameterEncoder`; add a non-cloning `oid0()` accessor.
- **P11 [LOW]** `CommandComplete` re-parses its tag per accessor (`:40-42`); memoize the parsed
  record at decode time. (Confirmed genuinely low -- per-query, not per-row.)

Non-findings (so they are not re-investigated): `TCP_NODELAY` is on and extended sequences
are correctly batched into one write; the 8KB read buffer is reused (a 64KB buffer may cut
compaction frequency -- cheap to try with P3); connect/auth is RTT-bound, not CPU-bound.

Suggested order: P2 -> P5 -> P7/P8/P10 -> P6 -> **P1** -> P3 + P4 (the two throughput
redesigns, last and benchmark-gated).

---

## 6. What changed since analysis-002 (verified fixed)

- H1 pull-stream auto-close on full drain -- fixed (`ca83a21`).
- M3 mark connection broken on write/flush failure -- fixed (`6ba70c4`).
- M4 `QueryMode.SIMPLE` honored on the parameterized path -- fixed (`ba5af25`).
- M5 simple-query `getString` uses session `client_encoding` -- fixed (`b58f8f2`).
- M6 prepared-statement promotion-counter map bounded -- fixed (`a7760fb`).
- Literal NUL byte in `CoreConnection` cache key -- fixed (`875a661`).
- `loginTimeout` enforced across the whole handshake -- added (`9074908`/`c1a3de4`/`d4c1645`).
- Build hardening C0.6-C0.8 present; multi-host connect implemented; `DatabaseMetaData`
  runs real catalog queries (roadmap N3.3).

Still open from rounds 1-2: the entire S-prior list (weak TLS defaults, no-op trust manager,
secret-zeroing hygiene), the protocol UNLIMITED default cap (M2), byte[]-record equality (M1),
no CI (H4), and the JDBC contract gaps (C2/C3/C4).

---

## 7. Prioritized recommendations

Tier 1 -- security regressions from the new feature (do first):
1. **S1**: zero the SCRAM-resolved secret on all handshake exits (Authenticator cleanup hook
   called in a `finally`); **S2**: release ownership on `begin`'s throw paths.
2. **S3**: stop accepting `authenticationPluginClassName` from the URL; type-check before class
   init (`Class.forName(name, false, loader)`); document as trusted-equivalent-to-code.
3. **S4**: document that providers must reject non-TLS; consider a stronger default when a
   provider is configured.

Tier 2 -- correctness:
4. **C1**: resolve parameter codecs by OID (not by Java class) so range/array binding is correct
   before N3.1 lands.
5. **C2**: enforce `setQueryTimeout`/`setNetworkTimeout`/`maxFieldSize` (or throw), never silently
   ignore. **C3**: wire the compat `PSQLException` factory. **C4**: multiple results + parameter typing.
6. **S5/S-prior**: finish secret zeroing (`Secret.toUtf8Bytes`, MD5 concat, `PBEKeySpec`); reconcile
   the TLS default posture with ADR-0009 (round-2 N2 items).

Tier 3 -- performance (measure-first, behind the JMH harness):
7. **P2** (trivial) then **P5**, **P7/P8/P10**, **P6**; then **P1** (batch pipelining, biggest
   user-visible win); then **P3 + P4** (the throughput redesigns, benchmark + fuzz gated).

Tier 4 -- carried maturity items: CI on the PG matrix + PgBouncer (H4/N1.6), the protocol default
message cap (M2/N2.2), and a fresh deep pass over the protocol codecs, transport/concurrency, and
`SqlParser` correctness that this round did not re-examine (see the coverage caveat in the header).
