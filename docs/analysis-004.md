# pg-java: Comprehensive Due-Diligence Audit (round 4)

Status: review snapshot as of 2026-07-01 (branch master).

Scope and method: a technical due-diligence review reconciling the plan in
`docs/plans/overall.md` against the real code, validating the ADR assumptions, and
laying out what is left to do, per `docs/plans/audit-prompt.md`. This round is
**static analysis only**: the project was not built or run and no tests were
executed. Every finding is from reading source; the five most severe were
re-verified directly against the cited files. Test-coverage verdicts describe what
exists, not what passes. All text is plain ASCII with `file:line` references.

---

## 1. Executive summary

- **The code is real and substantially complete.** This is not scaffolding. All 13
  ADRs are written, the protocol module is a clean sans-I/O codec, and the driver
  is code-complete against its own MVP cut line and well beyond it (COPY,
  LISTEN/NOTIFY, XA with real 2PC, updatable result sets, catalog metadata,
  PgBouncer support all exist). ~30 of 39 sampled "done" items in the post-MVP
  plan genuinely hold up.
- **The single biggest thing to fix next is CI.** There is **no CI of any kind** --
  no `.github`, no pipeline anywhere. The Maven quality gates (enforcer, spotless,
  jacoco, failsafe) have nothing running them, and the 79 integration-test classes
  require Docker behind a profile that nothing triggers. Nothing green is enforced.
  Every other finding is invisible until this exists.
- **Test discipline is high but coverage is deceptively hollow.** Zero disabled
  tests, zero assertion-free tests, real golden hex vectors for core messages, real
  PgBouncer ITs. But there is **no unit test of the SCRAM exchange itself** (no RFC
  vectors, no forged-signature rejection), whole TLS-material features (mTLS, CRL,
  version pinning) have no test of either kind, and two MVP bullets (the
  `DataSource`, batch execution) plus large objects and all `DatabaseMetaData`
  catalog queries have zero tests.
- **Security primitives are strong; security defaults are not.** SCRAM
  server-signature verification, channel-binding digest selection (RFC 5929),
  secret zeroing in a `finally`, URL/`toString` redaction, and SQL-identifier
  quoting are all correct. But the shipped default is `sslmode=prefer` with a
  **non-validating trust manager and silent plaintext fallback**, and a cleartext
  password will be sent over a plaintext socket with no refusal or warning. "Secure
  by default" (ADR-0009) is not currently true. The plan knows this (N2.1/N2.2/N2.9
  are open).
- **One data-integrity bug (Critical):** a multi-statement simple query
  (`execute("INSERT a; INSERT b")`) silently discards a trailing `ErrorResponse`
  and returns success even though the implicit transaction rolled back everything.
- **A 5-byte remote DoS (High):** an integer overflow in `FrameReader` defeats the
  message-size guard, and the shipped default size limit is unlimited, so a hostile
  length prefix allocates a ~2GB array.
- **The prepared-statement cache's headline safety property is inert (High):** the
  `search_path`-sensitive cache key that ADR-0012 exists to provide does nothing,
  because `search_path` is never in the map it reads from -- so the same SQL returns
  rows from the wrong schema after a `SET search_path`.
- **Cancellation and query-timeout are quietly broken in two ways (High):** they
  target `config.firstHost()` rather than the host the connection landed on (silent
  no-op under multi-host/load-balancing), and the client query timer is armed only
  *after* the first server flush, so `setQueryTimeout` typically never fires for a
  genuinely slow query -- the exact case it exists for.
- **`oid` columns throw on the prepared path (High):** `Int8Codec` claims the
  4-byte `oid` type but decodes 8 bytes in binary, and a test enshrines the wrong
  preference.
- **The pgjdbc drop-in claim is not yet real:** the compat
  `PSQLException`/`ServerErrorMessage` bridge is dead code never wired in, so
  `catch (PSQLException)` -- the most common pgjdbc-specific pattern -- silently
  never matches. This matches the plan's open N4.1.
- **XA is unsafe (High):** `PgXAResource` never associates the xid with a
  transaction, so a transaction manager can commit or prepare the wrong work with
  no error.
- **Where the code is good, it is genuinely good:** the protocol codec's defensive
  decoding, the zero-`synchronized`/`ReentrantLock` concurrency discipline, the
  pull-stream's deferred-Sync bounded-fetch design, and the SQL lexer's core cases
  (nested block comments, dollar-quote tags, placeholder-in-literal skipping) are
  all solid, idiomatic modern Java.
- **Net:** this is a strong, honest, ~80%-there driver with a clean architecture and
  an unusually candid plan. It is *not* yet the "best Postgres JVM driver," and the
  gap is not features -- it is CI, a cluster of confirmed correctness bugs, and the
  security-default reconciliation. Trust before breadth, exactly as the plan's own
  N1/N2 sequencing says.

---

## 2. Scorecard

| Dimension | Rating | One-line justification |
|---|---|---|
| Correctness | Weak-to-Adequate | Core happy paths solid and well-modeled, but a confirmed data-integrity bug (multi-statement swallow) plus High defects in cache keying, `oid` decode, cancel routing, and temporal edges. |
| Concurrency / I/O | Adequate | Excellent discipline (zero `synchronized`, `ReentrantLock`, no `ThreadLocal`), but the NOTIFY listener never marks the connection busy, so concurrent socket reads can corrupt; no connection-level guard means misuse corrupts rather than errors. |
| Security | Adequate | Primitives (SCRAM, channel binding, secret hygiene, redaction, injection safety) are strong; defaults (`prefer`, no cert validation, cleartext-over-plaintext, unlimited buffer, reflective loader) contradict ADR-0009. |
| Architecture | Adequate-to-Strong | Strict layering mostly holds and `java.sql` never leaks below JDBC; but jdbc reaches around core to `protocol` (Oids, TransactionStatus) and the "interfaces-first" native API has drifted onto the concrete class. |
| Quality (code) | Strong | ASCII-clean, zero TODO/FIXME, zero dead scaffolding, dependency policy exactly matches ADR-0002, palantir-formatted, comments explain "why." |
| Test coverage | Weak | Broad ITs exist but **nothing runs them** (no CI); no SCRAM unit test, no differential/pinning test, untested MVP bullets, report-only coverage with no thresholds. |
| Plan accuracy | Adequate | Mostly honest and candid about open items; but `(unit+it)` claims are systematically optimistic on the unit half, C23.6 "multiple results" is outright false, and C2.13/C2.14 "ground-truth from libpq/Wireshark" overstates a spec-derived corpus. |

---

## 3. Plan vs. reality

Verified checkbox-by-checkbox against code and tests. The deltas that matter:

### Phases 0-14 (85 claimed-done items; 66 fully hold)

Both unchecked items (C0.9 CI, C11.4 pipelining) are honestly absent. The recurring
pattern is **optimistic `(unit+it)` claims with the unit half missing** for core
Phases 11-14:

| Item | Claimed | Actual | Verdict |
|---|---|---|---|
| C2.14 wire corpus | structured corpus, all categories | 14 fixtures; no extended-query, no COPY, no SASL fixtures | PARTIAL |
| C7.3 TLS material (mTLS/CRL/SNI/version/custom ctx) | unit+it | code complete, zero tests of either kind | UNTESTED (worst gap in 0-14) |
| C7.2 | negative TLS matrix | expired-cert case untested | PARTIAL |
| C8.1 cleartext | unit+it | no IT | PARTIAL |
| C8.5 unsupported-mechanism error | unit+it | code present, path untested | PARTIAL |
| C10.9 type-cache invalidation | on DDL/search_path | manual-only via reset(), untested | PARTIAL |
| C12.2 prepared cache | search_path key + memory budget + 0A000 re-prepare | key component inert; budget is entry-count not bytes; 0A000 untested | PARTIAL |
| C13.1-13.3 transactions | unit+it | IT only, zero unit tests | PARTIAL |
| C14.2 query timeout | unit+it | firing tested only in JDBC module, not core | PARTIAL |

C1.3 (size limit checked before body read), C2.13 golden vectors, C3.3 fuzzing, and
the auth/TLS happy-path ITs are all genuinely DONE.

### Phases 15-24 + N1-N8 (39 sampled; ~30 fully hold)

- **Genuinely done and tested:** C15.1/15.3, C16.1 (+6 PgBouncer ITs), C17.1/17.2
  COPY, C23.1-4/7-12/14, N1.1-N1.5, N2.6, N2.8, N3.1/3.2/3.5/3.6/3.7, N4.5.
- **Claimed done but incomplete/untested:** C18.1 (background NOTIFY listener: zero
  tests), C19.1 large objects (zero tests despite "unit+it"), C20.1 multi-host (one
  unit test, no IT), C22.1 logging ("across connect/auth/query/error" is really 3
  debug lines), C23.5 DataSource (never functionally tested), **C23.6 "multiple
  results" is false** -- `getMoreResults` hardcodes `return false`, C23.13 batch
  (zero tests), N3.3 catalog queries (all untested, stale class Javadoc, ~11 methods
  still shaped-empty as claimed).
- **Phase 24 verified absent** (JMH, pinning test, differential harness, coverage
  gates, docs site, CI, release eng), except a JaCoCo aggregation module exists
  (report-only, no thresholds).
- **N4.1-N4.4, N5.x, N6.x, N7.x genuinely absent**, consistent with the plan.
- **Done but not in the plan:** the JaCoCo module; the fully-written-but-unwired
  `PSQLException`/`PSQLState`/`ServerErrorMessage` compat classes;
  `QueryTimeoutIT`/`NetworkTimeoutIT` beyond the N3.6 list; protocol
  `CopyBothResponse` decoding pre-staging replication.

### MVP cut line reality

Works end-to-end: TLS+SCRAM(+trust/cleartext/MD5), simple+extended protocols, pull
stream, scalar/temporal codecs, transactions, cancellation/timeouts (with the
arm-after-prime caveat), prepared statements+cache, the JDBC
Driver/Connection/Statement/PreparedStatement/rewrite/ResultSet/metadata/generated-keys
chain, protocol 3.0 default. **Not genuinely done:** the simple `DataSource` (no
test ever gets a connection from it) and batching (implemented, non-pipelined which
the MVP allows, but zero tests).

---

## 4. Findings (ranked, most severe first)

**F1 -- Critical, CONFIRMED -- multi-statement simple query silently swallows
trailing errors and lost writes.** *(RESOLVED as N1.11: drain captures the trailing
ErrorResponse and throws after ReadyForQuery; see docs/plans/overall.md.)*
`pg-java-core/.../PullResultStream.java:189` (`drainToReadyForQuery`). After the
first `CommandComplete`, the stream completes and drains every remaining message
*including `ErrorResponse`* to `ReadyForQuery`, discarding it. Scenario:
`execute("INSERT a; INSERT b")` where `b` violates a constraint -- the whole
implicit transaction rolls back server-side, but the caller receives a success
summary and no exception or warning. Silent data loss. Fix: capture any
`ErrorResponse` seen during the drain and throw it after `ReadyForQuery`; surface or
explicitly reject multi-statement bodies.

**F2 -- High, CONFIRMED -- integer overflow in FrameReader defeats the size guard
(5-byte DoS).** *(RESOLVED as N2.10: long arithmetic + fail-fast ProtocolException;
boundary tests in FrameReaderTest/FuzzDecodeTest.)*
`pg-java-protocol/.../framing/FrameReader.java:94`. `int frameLength = (typed ? 1 :
0) + length;` overflows to `Integer.MIN_VALUE` when `length == 0x7FFFFFFF`, so the
`available() < frameLength` short-read guard at line 95 is bypassed and line 100
allocates `new byte[~2GB]` from a 5-byte header. Only reachable when
`maxMessageLength == UNLIMITED` -- which is the shipped default (see F4), so the two
compound. The existing fuzz test uses `0x3FFFFFFF` and never hits the boundary. Fix:
compute `frameLength` as `long`, or reject `length > Integer.MAX_VALUE - 1` up front.

**F3 -- High, CONFIRMED -- insecure TLS defaults contradict ADR-0009's "validating
defaults."** *(RESOLVED as N2.1/N2.3 via the documentation route: ADR-0009 no longer
claims validating defaults, and a connect-time WARN fires for unauthenticated
transports; a stronger default remains a deliberate product choice.)*
`pg-java-core/.../PgConnectionConfig.java:247` (`sslMode = SslMode.PREFER`).
`prefer`/`require` use `INSECURE_TRUST_MANAGER` (no cert validation,
`TlsContexts.java:57-59`) and silently fall back to plaintext if the server answers
`SSLRequest` with `'N'` (`PgConnections.java`). Combined with F5, a MITM declines SSL
then sends `AuthenticationCleartextPassword` and harvests the password in clear.
Fix: default to `require` or stronger, or correct ADR-0009 to describe the
libpq-matching `prefer` default and stop claiming "secure by default."

**F4 -- High, CONFIRMED -- default message-accumulation buffer is unbounded (DoS).**
*(RESOLVED as N2.2 (1 GiB default message cap) + N2.11 (checkValueLength wired into
the DataRow path).)*
`PgConnectionConfig.java:265` (`sizeLimits = SizeLimits.unlimited()`) passes
`maxMessageLength=0` to the decoder. A hostile server's large length prefix drives
unbounded heap allocation. Also note `SizeLimits.checkValueLength` is dead code (no
callers), so ADR-0008's per-value cap is unenforced. Fix: ship a sane non-zero
default cap; wire `checkValueLength` into the DataRow path.

**F5 -- High, CONFIRMED -- cleartext password sent over plaintext with no default
refusal or TLS gate.** *(ADDRESSED as N2.12: a WARN now fires at the moment of
disclosure, before the password is sent; hard refusal stays opt-in per the N2.1/N2.9
posture and is tracked in docs/follow-up.md (N2.9 section).)*
`StandardAuthenticator.java:88` sends `PasswordMessage` without checking
`exchange.isTls()`; `require_auth` defaults to null and is method-based only, never
tying cleartext/MD5 to TLS. Fix: refuse cleartext (and ideally MD5) over a non-TLS
channel unless explicitly permitted.

**F6 -- High, CONFIRMED -- prepared-statement cache is not search_path-sensitive
(wrong-schema results).** *(RESOLVED: setSearchPath now records the value and
SessionCommands invalidates the cache on top-level SET/RESET search_path, RESET ALL,
and DISCARD; see the C12.2 correction in overall.md. Note the wrong-rows scenario was
overstated for PostgreSQL 9.3+, which re-parses on search_path change -- the concrete
failures fixed were the inert key, and DISCARD ALL breaking cached statements (26000).)*
`CoreConnection.java:209`: the cache key appends
`runtimeParameters.getOrDefault("search_path", "")`, but `search_path` is not a
`GUC_REPORT` parameter, so the server never sends it via `ParameterStatus`, and
`setSearchPath` (`:491`) never updates the map -- the key component is a constant
empty string. Scenario: cache `SELECT * FROM t` under `search_path=a` (resolves
`a.t`); `SET search_path=b`; the same SQL hits the cached statement and returns
`a.t` rows. This is the exact aliasing bug ADR-0012 exists to prevent. Fix: track
`search_path` explicitly (intercept `SET`/`set_config`), or invalidate on
search_path-affecting commands.

**F7 -- High, CONFIRMED -- cancel and query-timeout target the wrong host.**
*(RESOLVED: PgConnections threads the winning host into CoreConnection.connectedHost
and Cancellation targets it; see the C20.1 note in overall.md. The plaintext-only
cancel side connection remains a separate pre-existing gap.)*
`Cancellation.java:38` opens the side connection to `config.firstHost()`, ignoring
which host the connection actually landed on after multi-host failover /
`loadBalanceHosts` shuffle. The `CancelRequest` carries the right key to the wrong
backend -- a silent no-op, and since `setQueryTimeout` rides on this path, timeouts
silently do nothing too. Fix: carry the connected `HostAndPort` into
`CoreConnection` and use it in `cancel()`.

**F8 -- High, CONFIRMED -- client query timeout is armed only after prime(), so it
rarely fires.** *(RESOLVED: the timer is armed before the request is sent and disarmed
via the stream's constructor-registered close hook on every exit path; a bare pg_sleep
is now cancelled on both protocol paths. See the N1.2 entry in overall.md.)*
`CoreConnection.java:126-140,335-357`: the stream is constructed and `prime()`
blocks on the first `channel.next()` *before* `withQueryTimeout` schedules the timer,
and `withQueryTimeout` skips already-released streams. An extended-protocol
`SELECT pg_sleep(3600)` blocks in `prime()` for the full hour with no timer armed;
non-row commands (UPDATE/DELETE/DDL) that complete during prime are never covered at
all. The plan (N1.2) admits a limitation but understates it -- this is the primary
use case of a query timeout. Fix: arm the timer before sending the request; disarm
in `completeAndRelease`.

**F9 -- High, CONFIRMED -- `oid` columns throw on the prepared (binary) path.**
*(RESOLVED: dedicated 4-byte unsigned OidCodec; see the N3.2 correction in overall.md.)*
`ScalarCodecs.java:116,130`: `Int8Codec` claims both `INT8` and `OID` and returns
`FORMAT_BINARY` as preferred, but PostgreSQL's binary `oid` is 4 bytes and
`binaryInt64` requires 8. Any query selecting an `oid` column past `prepareThreshold`
throws "expected 8 bytes"; every getter (including `getString`) fails.
`ResultFormatPolicyTest` enshrines the wrong preference. Fix: dedicated 4-byte `oid`
codec, or `preferredFormat=TEXT` for `oid`.

**F10 -- High, CONFIRMED -- NOTIFY listener does not mark the connection busy.**
*(RESOLVED: a listening state rejects queries while the listener owns the socket,
non-async messages mark the connection broken instead of being discarded, and
stopListening() cleanly returns the connection to query duty; see the C18.1 note in
overall.md.)*
`CoreConnection.java:829-850`: the virtual-thread reader loops on blocking socket
reads but never sets `busy`, so a subsequent `execute()` on the owner thread passes
`requireIdle()` and both threads read the same `WireChannel` concurrently --
interleaved frame corruption, not a clean error. Non-async messages the listener
reads are also silently discarded, and the only shutdown is closing the connection.
Fix: set a listening state that rejects queries; provide a stop mechanism.

**F11 -- High, CONFIRMED -- XADataSource ignores the xid.** *(RESOLVED: `PgXAResource`
now tracks the started branch by its gid, `start`/`end`/`prepare`/one-phase `commit`
reject a foreign xid with `XAER_NOTA` (a second concurrent branch with `XAER_PROTO`),
`recover()` filters `pg_prepared_xacts` by `current_database()`, and SQLSTATE 42704 from
`COMMIT`/`ROLLBACK PREPARED` maps to `XAER_NOTA` instead of `XAER_RMERR`. Recorded under
N8.2; unit-tested in `PgXAResourceTest`.)*
`PgXAResource.java:34-66`: `start`/`end` ignore the xid and flags; `prepare(xid)`
prepares whatever transaction is open; `commit(xid, onePhase)` commits the current
local transaction regardless of xid. A TM that interleaves branches commits the
wrong work with no error. `recover()` also scans all of `pg_prepared_xacts` without
a `current_database()` filter, and every `SQLException` maps to `XAER_RMERR` (so
already-completed transactions look like resource errors and the TM retries
forever). Fix: track the started xid, reject mismatches with `XAER_NOTA`/`XAER_PROTO`,
map "unknown gid" to `XAER_NOTA`.

**F12 -- High, CONFIRMED -- reflective auth-plugin loader runs class init +
constructor before the type check.** *(RESOLVED by the landed N2.9: both loaders resolve
via `Class.forName(name, false, loader)` and check assignability to the seam before the
class initializer/constructor runs; the native `PgDriver` reads the plugin class name only
from `Properties`, never the URL query. Unit-tested (`AuthenticationPluginLoadingTest`,
`AuthenticationPluginAdapterTest`) via a gadget whose static-init/constructor is proven not
to run on rejection.)*
`PgDriver.java:109` / `AuthenticationPlugins.java:35`:
`Class.forName(name).getDeclaredConstructor().newInstance()` executes the named
class's static initializer and constructor *before* the `instanceof
AuthenticationProvider` check, and the class name is accepted from the URL query
string (which wins over `Properties`). Any attacker who controls part of the JDBC URL
can trigger side effects of an arbitrary classpath class. Fix: `Class.forName(name,
false, loader)`, assignability check on the `Class`, then instantiate; stop honoring
the URL query form. (This is the plan's open N2.9.)

**F13 -- High (for the drop-in claim), CONFIRMED -- compat `PSQLException` bridge is
dead code.** *(RESOLVED by the landed N4.1: a `SqlExceptionFactory` seam
(`PgExceptionFactories` registry) is consulted by `PgSqlExceptions.fromPgException` before
the default mapping, and the compat `org.postgresql.Driver` installs `PSQLException::from`
at class-load, so real server errors now surface as `org.postgresql.util.PSQLException`
carrying a `ServerErrorMessage`. Tested by `SqlExceptionFactoryInstallTest` and
`PgSqlExceptionsTest`.)*
`pg-java-pgjdbc-compat/.../PSQLException.java:57` (`from`) is called only from its
own test; no factory is installed despite the class Javadoc claiming one is. Real
errors surface as plain `java.sql` types, so `catch (PSQLException)` /
`getServerErrorMessage()` -- the most common pgjdbc-specific pattern -- silently never
matches. `ServerErrorMessage` is likewise unreachable. Matches open N4.1; the
module-info's "existing pgjdbc clients run unchanged" is overstated.

**F14 -- Medium, CONFIRMED -- several temporal/codec decode gaps throw or corrupt.**
*(RESOLVED: `timestamptz` infinity now decodes to `OffsetDateTime.MAX/MIN`; BC dates and
years >= 10000 parse via custom `DateTimeFormatter`s (unsigned 4-10 digit proleptic year +
trailing ` BC` era), dropping the `replace(' ','T')` that produced `TBC`; date/timestamp/
timestamptz infinity sentinels round-trip on encode; `SimpleRow.get(i,Class)` decodes via
the column-OID/format codec then converts (so `get(i,List.class)` on `text[]` no longer
picks `bool[]`); and `getString` on a binary `bytea` returns the `\x` hex literal. Text-only
paths (no binary temporal decode yet; that is N5.5); BC/wide-year *encode* still emits ISO
proleptic form, a separate enhancement. Unit-tested in `ScalarCodecsTest`,
`SimpleRowBinaryDecodeTest`.)*
`TemporalCodecs.java`: `timestamptz 'infinity'` throws (`:92`, the sentinel switch
exists for `timestamp` but not `timestamptz`); BC dates and years >= 10000 throw a
raw `DateTimeParseException` (`:42,81,95`; the timestamp path even corrupts ` BC` to
`TBC` via `replace(' ','T')`); infinity sentinels don't round-trip on encode.
`SimpleRow.java:134` -- `get(i, Class)` resolves the codec by requested Java type,
ignoring the column OID/format (e.g. `get(i, List.class)` on `text[]` picks the
bool[] codec and throws). `SimpleRow.java:60` -- `getString` on a binary `bytea`
column returns bytes-as-chars instead of the hex literal. Fix each at the cited site;
decode via the column-OID codec first, then convert.

**F15 -- Medium, CONFIRMED -- JDBC error fidelity lost at the SQLException surface
(ADR-0007).** *(RESOLVED: `PgSqlExceptions` now folds server DETAIL/HINT into the
`SQLException` message (pgjdbc-style `\n  Detail:`/`\n  Hint:`) instead of attaching
synthetic `setNextException` entries that corrupted the standard `getNextException`
batch idiom; the full structured fields (detail/hint plus position/schema/table/column/
constraint) remain retrievable via `getCause().serverMessage()`. `PgConnection
.setTransactionIsolation`/`setReadOnly` now wrap core calls in the same
`RuntimeException -> PgSqlExceptions.wrap` pattern as the other mutators, so no unchecked
`PgException` can leak from a `java.sql.Connection` method. A server-field-bearing
`SQLException` subclass for callers that do not load the compat driver stays a follow-up.
Unit-tested in `PgSqlExceptionsTest`.)*
`PgSqlExceptions.java:76`: server DETAIL/HINT are attached as chained `SQLException`s
via `setNextException`, so code iterating `getNextException` (the standard batch
pattern) sees synthetic errors; position/schema/table/column/constraint are dropped
entirely (available only via `getCause()`). Also
`PgConnection.setTransactionIsolation`/`setReadOnly` (`:196,230`) don't wrap core
calls, leaking unchecked `PgException` from `java.sql.Connection` methods. Fix: fold
detail/hint into the message, expose server fields on an unwrappable type, wrap all
core calls.

**F16 -- Medium, CONFIRMED -- generated-keys RETURNING rewrite matches inside
literals/comments.** *(RESOLVED: `PgStatement` now detects the leading command and an
existing `RETURNING` clause via the SQL lexer (`SqlParser.firstKeyword` /
`SqlParser.containsKeyword`, which reuse the parser's string/quote/dollar-quote/comment
`copy*` helpers) instead of raw-string regex + `startsWith`. A `returning` inside a
string literal no longer suppresses the append, a leading block comment no longer defeats
DML detection, and a read-only `WITH ... SELECT` with a DML keyword in a comment is left
alone. The N3.7 residual "keyword hidden inside a string literal (naive-regex detection)"
is closed. Follow-up noted: a trailing comment AFTER a real DML statement could still get
`RETURNING` appended inside it -- needs a lexer-based end-of-first-statement locator, a
separate change. Unit-tested in `PgGeneratedKeysRewriteTest`.)*
`PgStatement.java:243-286`: `\breturning\b` and the DML-prefix check operate on raw
SQL. `INSERT INTO t(msg) VALUES ('use returning here')` skips the append and
`getGeneratedKeys()` returns silently empty; a leading `/* hint */` defeats DML
detection; `WITH ... SELECT ... -- delete` wrongly gets ` RETURNING *` appended and
errors. Fix: detect via the lexer, not regex.

**F17 -- Medium, CONFIRMED -- `isValid(timeout)` ignores its timeout.** *(RESOLVED:
`PgConnection.isValid(int)` now routes through `core.isValid(Duration.ofSeconds(timeout))`,
which bounds the `SELECT 1` socket read via `Transport.setReadTimeout` and restores the
configured socket timeout in a `finally`; `timeout == 0` maps to `Duration.ZERO` -> an
unbounded read, matching the JDBC "no timeout applied" contract, and a negative timeout
still throws `SQLException` before any core call. A hung server can no longer make
`isValid(2)` block past its deadline. it: `DriverConnectIT` asserts the negative-timeout
throw and that positive/zero timeouts succeed on a live connection.)*
`PgConnection.java:323`: calls the no-arg `core.isValid()` even though
`CoreConnection.isValid(Duration)` exists and does the correct bounded read. Against
a hung server, `isValid(2)` blocks indefinitely -- bad for every pool built on this
driver. One-line fix.

**F18 -- Medium, CONFIRMED -- SQL lexer ignores `standard_conforming_strings`;
`setObject(targetSqlType)` ignored for non-null.** *(RESOLVED (both halves): (1)
`SessionBootstrap` now refuses `standard_conforming_strings=off` at connect time (under the
default `forceSessionDefaults`), with a clear `PgConnectionException`, rather than letting the
JDBC lexer silently mis-lex a backslash-escaped quote and desync placeholder numbering;
callers who must keep it off can set `forceSessionDefaults(false)` and accept the relaxed
lexing guarantee (ADR-0011). (2) `PgPreparedStatement.setObject(idx, x, targetSqlType)` now
coerces a non-null value to the Java type implied by the JDBC `Types` code (int2/4/8, float4/8,
numeric, bool, char/varchar) before binding, so `setObject(1, "42", Types.INTEGER)` reaches the
server as an int4 instead of a varchar the server rejects. The larger core `TypedValue`-carrier
route (server-side cast of the text form for target types with no matching Java codec) is left
as a follow-up. unit: `PgConnectionsTest.refusesStandardConformingStringsOff`; it:
`ResultSetQueryIT.setObjectHonorsTargetSqlTypeForNonNull`.)*
`SqlParser.java:139` honors backslash escapes only in `E''` strings and never
consults the session `standard_conforming_strings` (which core tracks but nothing
reads); under `scs=off` a `'It\'s'` literal is mis-lexed and placeholder numbering
desyncs. `PgPreparedStatement.java:326` ignores `targetSqlType` for non-null values,
so `setObject(1, "42", Types.INTEGER)` binds text and the server rejects it. Fix:
refuse `scs=off` at bootstrap (pgjdbc's approach) or thread the flag in; honor
`targetSqlType`.

**Also confirmed, Medium/Low (abbreviated):** prepared cache has no byte-based memory
budget and its eviction does a synchronous `Close`+`Sync` on the hot path
(`CoreConnection.java:232`), and `deallocate` no-ops when busy so a statement closed
mid-stream leaks server-side permanently; unbounded early `close()` of an extended
stream drains the entire remaining result set (`PullResultStream.java:130`); `money`
decodes wrong under non-C `lc_monetary` silently (`MiscCodecs.java:66`); `{fn}`
escape table covers only 5 functions; unsupported Java parameter types are silently
`toString()`'d (`ParameterEncoder.java:63`); `numeric` NaN/Infinity throw on decode;
scrollable-RS `getInt` skips the range check that forward-only enforces;
`warnings`/`notifications` queues grow unbounded; the compat `org.postgresql.Driver`
has one unsynchronized static mutable field.

*Triage/disposition of this cluster:* **Fixed** -- scrollable-RS `getInt`/`getLong` now
reject an out-of-range (or fractional) value instead of silently truncating, matching the
forward-only `SimpleRow` (`MaterializedResultStreamTest`); and the compat `Driver`'s
`registeredDriver` field is now `volatile`. **Deferred (tracked in docs/follow-up.md):** the
prepared-statement `deallocate`-while-busy server-side leak (needs a deferred-deallocation queue
and a server test). **Design choices / already-tracked, left as-is (not bugs):** `numeric`
NaN/Infinity throwing on `getBigDecimal` (correct -- `BigDecimal` cannot represent non-finite;
`getDouble` still reads it), the entry-count LRU (byte budget tracked under C12.2), the
idle-path eviction `Close`+`Sync`, early-`close()` full drain (ADR-0005 auto-release contract),
`money` under non-C `lc_monetary` (documented codec limitation), the small `{fn}` escape table
(incomplete feature), the `toString()` fallback for unknown parameter types (deliberate
server-inference), and the per-query-bounded `warnings`/`notifications` queues.

---

## 5. ADR assumption validation

| ADR | Assumption (one line) | Verdict | Evidence |
|---|---|---|---|
| 0001 I/O and concurrency | Blocking orchestration, virtual-thread-friendly, never `synchronized` across I/O | HOLDS | Zero `synchronized` in the whole tree; `ReentrantLock` on transport writes. Caveat: NOTIFY listener bug (F10); pinning test never committed (N1.7). |
| 0002 Module boundaries | Strict jdbc->core->protocol, `java.sql` never below jdbc, zero-dep protocol | AT RISK | Dep direction and `java.sql` containment hold; but jdbc `requires protocol` and imports Oids/TransactionStatus directly (N4.4). |
| 0003 Testing | Golden fixtures, mock server, TLS negatives, fuzz, PG matrix in CI, differential | AT RISK | Mock server, PgBouncer ITs, seeded fuzz present; but no CI, no differential harness, no pinning test, corpus hand-derived not captured, coverage report-only. |
| 0004 Compatibility | 3.0 default, capability gating, variable BackendKeyData | HOLDS | Protocol default 3.0, 3.2 opt-in; variable-length cancel key preserved as raw bytes. |
| 0005 Pull-first streaming | Pull cursor, transient row, close() drains and restores clean state | AT RISK | Contract, busy-enforcement, transient row, auto-close correct; but multi-statement drain swallows errors (F1) and unbounded early-close drains everything. |
| 0006 Public native API | Interfaces-first, idiomatic, no speculative machinery | AT RISK | No speculative machinery, but most of the API lives only on `CoreConnection` (interface drift) and `begin()` doc contradicts the eager implementation. |
| 0007 Exceptions | Full server-error fidelity on every exception; typed hierarchy | AT RISK | Class->subtype mapping mostly right; full fidelity not preserved at JDBC surface (F15); PSQLException bridge dead (F13); lexer leaks unchecked IAE. |
| 0008 Buffers | Pre-read size caps before body read; bounded growth | AT RISK | Frame guard exists but overflows (F2); default unlimited (F4); per-value cap dead code. |
| 0009 TLS | Validating defaults, secure by default | AT RISK | Spectrum/`ssl=true`/direct-TLS/CRL/SNI/channel-binding-require all correct; default `prefer`+non-validating+plaintext-fallback violates the central promise (F3, F5). |
| 0010 Secrets | Clearable, zeroed after use, never logged, URLs redacted | HOLDS | `cleanup()`-in-`finally`, inline zeroing of cleartext/MD5, redaction all correct; minor un-zeroed intermediate buffers (Low). |
| 0011 Type system | Forced UTF8/ISO defaults, conservative binary, cache invalidation | AT RISK | Forced-defaults machinery real; but `oid`-binary defect (F9) breaks the binary path, and DDL/search_path cache invalidation is aspirational (manual `reset()` only). |
| 0012 Prepared/query-mode | search_path-sensitive LRU with memory budget, 0A000 re-prepare | AT RISK | Threshold/unnamed/query-modes/0A000 hook present; search_path key inert (F6), budget is entry-count not bytes, eviction leak/cost defects. |
| 0013 Pooler compat | Pooler-safe mode, documented feature loss | HOLDS (thinly) | SIMPLE/UNNAMED modes genuinely avoid server state; cache disabled there; but wrong-host + plaintext-only cancel surface behind proxies; PgBouncer CI job absent. |

---

## 6. What is left to do (prioritized, sequenced)

**(a) To reach a credible MVP artifact -- do these first, roughly in order:**

1. **Stand up CI (N1.6).** Unit on push/PR; the failsafe integration matrix (PG
   14-18 + the existing PgBouncer ITs) on a schedule. Nothing below is trustworthy
   until regressions are caught. *Blocks everything.*
2. **Fix the confirmed correctness cluster:** F1 (multi-statement swallow), F6
   (search_path cache -- or disable the cache under a changed search_path), F9 (`oid`
   binary), F7 (cancel host), F8 (query-timeout arming), F10 (NOTIFY busy-state).
   Each is small and local.
3. **Reconcile security defaults (N2.1/N2.2):** ship `require`+ as default *or*
   correct ADR-0009; add a non-zero message cap (F4) and fix the FrameReader overflow
   (F2); gate cleartext on TLS (F5); harden the reflective loader (F12).
4. **Close the untested-MVP-bullet gap:** tests for the `DataSource`, batch
   execution, large objects, and at least one DatabaseMetaData IT; a SCRAM unit test
   with RFC vectors and a forged-signature rejection.

**(b) To reach pgjdbc drop-in parity (N4):**

5. Wire the `PSQLException`/`ServerErrorMessage` factory (F13, N4.1); fix
   `getDriverName()` (N4.2); build the vendor-extension ring
   `PGConnection`/`PGobject`/`CopyManager`/`LargeObjectManager` (N4.3); resolve the
   jdbc->protocol leak by re-exporting Oids/TransactionStatus from core (N4.4).
6. Fix XA xid association (F11), `isValid(timeout)` (F17), `setObject(targetSqlType)`
   and the lexer `scs` gap (F18), the RETURNING regex (F16), and JDBC error fidelity
   (F15). Implement `getMoreResults` (C23.6) or stop claiming it.

**(c) To reach the "best driver" bar (N5-N7):**

7. Only after 1-4: the JMH harness with pgjdbc comparisons (N5.1) -- commit it early
   so every later change is measured. Then pipelining/batch rewrite (N5.2/N5.3, the
   biggest real-world speed gap), the FrameReader/WireChannel zero-copy work (N5.4),
   and binary numeric/temporal throughput (N5.5, unblocked once F9-class codec work
   is done). The per-row/per-column allocation foot-guns (per-frame `byte[]` copy,
   `CodecContext`-per-column, `getInt` routing through `getString`+parse) are all
   real and located, but are premature to chase before the benchmark harness exists.
8. The observability/pipelining-ergonomics moat (N6) rides the existing event SPI and
   is additive -- genuinely deferrable.

**Dependencies:** CI (1) gates the value of everything. F4 and F2 must land together
(either alone leaves the DoS). N5 speed work must not start before N5.1 (measure
first). N4.1 (F13) gates any honest "drop-in" claim.

---

## 7. Recommended plan edits

- **C23.6:** flip from `[x]`; "multiple results" is not implemented
  (`getMoreResults` returns false). Cross-reference the N3.4 deferral so the checkbox
  stops contradicting the follow-up doc.
- **C22.1:** soften -- logging is 3 debug lines, not "across
  connect/auth/query/error." Redaction is real; say that instead.
- **C2.13/C2.14:** correct "ground-truth fixtures from libpq/Wireshark" to
  "spec-derived fixtures"; the capture-based corpus is aspirational. Note the missing
  extended-query/COPY/SASL fixture categories.
- **C7.3, C18.1, C19.1, C20.1, C23.5, C23.13:** these are code-done but test-absent;
  annotate each as "code complete, tests pending" rather than plain `[x]`, or add the
  tests. C7.3 (TLS material) is the starkest -- zero tests of either kind.
- **N1.2:** strengthen the query-timeout caveat -- the arm-after-prime limitation
  defeats the *primary* use case (a slow query), not just a corner case (F8).
- **C12.2 / ADR-0012:** state that the search_path key component is currently inert
  (F6) and the "memory budget" is an entry-count cap, not a byte budget.
- **N2.1/N2.2/N2.9:** keep open (correct), but the executive text should stop
  implying "secure by default" is already true -- F3/F5 make it false today.
- **ADR-0009:** either change the default or edit the "validating defaults / secure by
  default" language to match the shipped `prefer`.
- **README:** "there is no usable driver code yet" is badly stale -- the driver is
  code-complete to MVP and beyond. Update the status (this is N1.10, still open).
- Add a plan item for the **FrameReader integer-overflow fix (F2)** and the **XA
  xid-association fix (F11)** -- neither is currently tracked.

---

## 8. Open questions

- **Do the 79 integration tests actually pass?** This round did not run them
  (static-analysis-only). Their *existence and substance* are verified; their
  green-ness is unknown. Running `mvn -Pintegration-tests verify` against the PG
  matrix would resolve it -- and is the fastest way to confirm which of the
  "code-done, test-absent" items actually work.
- **Does the ongres SCRAM client emit `gs2-cbind-flag='y'` when the client supports
  channel binding but the server offered only non-PLUS?** This determines whether
  `channelBinding=prefer` gives any downgrade detection. Not resolvable from this
  repo; needs a wire capture or reading the ongres source.
- **Is the 4-modified-files working-tree state (CoreConnection, ParameterEncoder, two
  secret tests) intended to be committed?** The git snapshot at review start showed
  them modified; part of the N1.2/N2.8 evidence sits in those uncommitted changes.
  Worth confirming they are not lost work.
- **What is the intended contract for a single enormous value (LOB-style)?**
  ADR-0005/0008 flag it as open; the codec materializes it and the per-value cap is
  currently dead code. A decision here affects the F4 fix.
