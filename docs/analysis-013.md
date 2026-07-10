# pg-java due-diligence audit (round 11) -- plan vs code, 2026-07-10

Tree: tarball snapshot at HEAD c9698fe (731 commits, 2026-06-19 .. 2026-07-10).
Auditor basis: full static read of all four driver modules plus bench and
compat-suites; standalone javac compilation of every main source set (protocol
with zero deps, core/jdbc/compat against stubbed slf4j + ongres-scram); the
git log; the committed baselines; and the fresh benchmark run supplied with
the audit request.

**Build/test caveat (state it up front): the Maven build and the test suite
could NOT be executed in this sandbox.** The egress proxy 403-blocks
repo.maven.apache.org (dependency resolution fails on the junit/testcontainers
BOMs) and no Docker daemon exists for Testcontainers. Verbatim failure:

```
[ERROR] Non-resolvable import POM: Could not transfer artifact
org.junit:junit-bom:pom:5.11.4 from/to central
(https://repo.maven.apache.org/maven2): authorization failed ... 403 Forbidden
```

What I could verify mechanically: all four modules' main sources compile clean
under `javac` 21 (protocol standalone -- the zero-dependency claim is real;
core/jdbc/compat against API stubs). Everything labeled CONFIRMED below is
confirmed by code trace, not by execution. Where analysis-012 (2026-07-08)
reports a green full build + integration run, I treat that as the last known
executed state and audit the ~40 commits since.

---

## 1. Executive summary

- **Verdict: this is a genuinely good driver with an unusually honest plan --
  but the plan went stale in three load-bearing places in the last 48 hours,
  and the newest commit (materialize-by-default JDBC result sets) introduced
  two new High correctness regressions that no prior audit has seen.**
- The core engineering is strong. The protocol module is production-grade
  (pre-read length caps, long-arithmetic overflow guards, flyweight zero-copy
  rows, fuzz tests); the SCRAM/TLS/channel-binding stack is correct by
  construction; the pipelined batch executor is carefully windowed and
  byte-budgeted; test quality is high (wire-level mock-server tests that pin
  Parse frames, not tautologies).
- **New High #1:** the Jul 9 change that materializes every default
  (fetchSize=0) JDBC result set drains rows via `getObject` and then serves
  `getString` as `Object.toString()`. On the now-DEFAULT path, `getString` on
  a bytea column returns `"[B@1a2b3c"` garbage, timestamps come back
  ISO-'T'-formatted (`2026-07-10T10:00` instead of `2026-07-10 10:00:00`),
  and booleans return `"true"` instead of `"t"`. Results now differ by
  fetchSize and diverge from both pgjdbc and this driver's own streaming path.
- **New High #2:** the same eager drain decodes every column of every row at
  execute time, so a single undecodable value fails the whole query:
  `SELECT 'NaN'::numeric` now throws from `executeQuery()` on the default
  path (numeric NaN/Infinity deliberately throw from the BigDecimal codec).
  pgjdbc returns the row and lets `getString`/`getDouble` work.
- **Plan staleness #1 (parity):** `overall.md` N4.7 still claims the pgjdbc
  suite baseline is "3821/3865 passing, 0 failures". The Jul 9 commit
  discovered those runs were vacuous (real pgjdbc was silently on the test
  classpath); the first honest baseline is **7093 testcases -> 4195 passed,
  2844 FAILED, 54 skipped**, with refcursor support alone worth 1536
  failures. The compat-suites docs were corrected; the master plan was not.
- **Plan staleness #2 (performance):** `overall.md` N5.1 claims "read-side
  allocation is already lower than pgjdbc (69-75% bytes/op)". The fresh run
  supplied with this audit shows the opposite: select allocation is now
  114-148% of pgjdbc and every non-COPY workload allocates more (insert 259%,
  types 313%). The read-side advantage was erased -- almost certainly by the
  same materialize-by-default change (per-row `Object[]` + eager boxed decode
  of all columns).
- **Plan staleness #3 (architecture):** ADR-0005 still says the pull model
  maps onto JDBC "with no whole-result buffering". Since Jul 9 the JDBC
  default buffers whole results. Defensible (it is what pgjdbc does, and it
  fixed ~400 interleaving failures), but the ADR and plan must say so.
- The four High findings analysis-012 left open are all confirmed still open
  in code: CI has never executed (the single biggest trust gap), the shared
  timeout timer does blocking cancel I/O, JDBC `getObject` returns java.time
  types, and `IllegalArgumentException` escapes `prepareStatement`.
- The strict-layering claim (N4.4, checked `[x]`) has quietly regressed:
  `pg-java-jdbc` imports `com.jackdb.pgjava.protocol.Oids` again, and the
  compat module imports `protocol.message.BackendKeyData` directly.
- Real bright spots to say plainly: the Hibernate 6.6.54 suite baseline is
  13546/16030 passing (278 failures) against the compat driver -- strong for a
  three-week-old codebase; COPY allocation is 3x better than pgjdbc; the
  select throughput lead (106-115%) is real.
- **Single biggest thing to fix next:** revert the materialized row storage
  from decoded `Object[]` to copied raw bytes + format codes with lazy decode.
  One change simultaneously fixes both new High regressions, restores getString
  fidelity and pgjdbc parity, and recovers most of the lost read-side
  allocation advantage. Second: push the repo to a hosted remote and get one
  green CI run -- every other claim in the plan is uninsured until then.

## 2. Scorecard

| Dimension | Rating | Justification |
| --- | --- | --- |
| Correctness / protocol fidelity | Adequate | Wire layer is Strong (caps, overflow guards, fuzzed); the JDBC value-fidelity layer regressed on Jul 9 (getString/toString, eager-decode failure amplification) and 5 known Medium contract gaps remain open. |
| Concurrency / I/O model | Strong (one Weak spot) | No synchronized across I/O anywhere in main code (verified by sweep); ReentrantLock/parkNanos discipline is consistent; the one violation is the shared single-thread timer doing blocking cancel connects (A12-H2, open). |
| Security | Adequate | TLS mode enforcement, verify-full, channel-binding downgrade protection, and secret lifecycle are well built; the insecure `prefer` default is a documented product choice; ADR-0010's buffer-zeroing clause is violated (A12-M6) and the TLS negative matrix (expired cert, mTLS, CRL, SNI, min/max) has zero automated tests. |
| Architecture / direction | Adequate | Pull-first core is coherent and the module split mostly clean, but jdbc->protocol imports regressed (N4.4), core's public API is a concrete 1587-line class, protocol types ride `requires transitive` onto the public surface, and ADR-0005's JDBC story no longer matches the shipped default. |
| Overall quality | Strong | Consistent style, ASCII gate enforced by test, why-comments dense and accurate, no TODO/FIXME debt in main, dead code minimal; docs are the most self-critical I have seen. |
| Test coverage | Adequate-Unknown | 241 test files / 94 ITs of genuinely high quality (frame-level assertions), but none executed here, CI has never run anywhere, and the shipped-but-untested list (N1.18: DataSource, metadata catalog, XA ring, TLS negatives, trust auth) is real. |
| Plan accuracy | Adequate | Through analysis-012 the checkboxes are unusually honest (dozens sampled, all backed by code+tests); the last two days broke it: N4.7 parity numbers are invalidated, N5.1 performance claims are contradicted by the fresh run, ADR-0005/N4.4 drifted, and one N1.17 item (A12-M15 maxRows) is fixed in code but still open in the plan. |

## 3. Plan vs reality, phase by phase

Method: I sampled every phase, read the primary implementation files for each,
and verified the named tests exist and assert what they claim. Items marked
"spot-verified" were read at the file level; I did not re-execute anything
(see caveat above). Phases whose items are pure protocol/message codecs
(1-3) were read nearly exhaustively; Phases 17-21 were sampled.

### Phases 0-3 (foundations, protocol primitives, messages, codec facade)

Verdict: **genuinely done**, and the strongest part of the codebase.

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| C0.7 zero-dep protocol / vetted core deps | [x] | Done | protocol compiles standalone under javac with empty classpath; `docs/dependencies.md` matches the POMs (ongres scram 3.4 + slf4j-api only) |
| C0.9 CI workflow | [ ] | Correctly open | `.github/workflows/ci.yml` exists; analysis-012 confirms zero hosted runs (remote is `nuc07.local`) |
| C1.3 frame reader, pre-read cap | [x] | Done | `FrameReader.java:180-186` cap checked before body wait; `:190-194` long-arithmetic overflow guard; `FrameReaderTest` covers 0x7FFFFFFF/0x7FFFFFFE boundaries |
| C2.5 CommandComplete long counts | [x] | Done | parsed-once memo incl. preallocated single-row tags (N5.7 P11) |
| C2.8 protocol-version-aware CancelRequest | [x] | Done | raw-bytes secret, never reinterpreted; `BackendKeyData.decode` rejects <4-byte secret (A8-F4), upper bound deliberately uncapped |
| C2.13/C2.14 golden corpus | [x] with caveat | Caveat still true | fixtures remain spec-derived; no libpq/Wireshark captures, no extended-query/COPY/SASL fixture categories (plan says so; still true) |
| C3.3 fuzz | [x] | Done | `FuzzDecodeTest` (40k seeded streams, allocation assertion on 1 GiB declared length) |

### Phases 4-8 (core foundations, transport/config, startup, TLS, auth)

Verdict: **done**, with the known and honestly-labeled test gaps.

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| C5.2 connection strings | [x] | Done | `ConnectionStringParser` incl. the A8-F6 unterminated-quote rejection |
| C5.6/C5.7 transports, no pinning | [x] | Done | `SocketTransport`/`TlsTransport`/`UnixSocketTransport`; zero `synchronized` across I/O in main code (swept); Unix read timeout is the parkNanos poll (A8-F1 fix present) |
| C7.2/C7.3 TLS matrix | [x] w/ coverage-gap notes | Notes accurate | verify modes + insecure trust manager per mode (`TlsContexts.java:56-66`); mTLS/CRL/SNI/min-max/custom-context/expired-cert have no tests (N1.18, still true) |
| C8.3/C8.4 SCRAM + channel binding | [x] | Done | `ScramAuthentication.java:104-129` require-mode downgrade protection (no TLS, no binding data, no PLUS offer all fail closed); secret cleanup on every exit path via `Authenticator.cleanup()` |
| C8.6 forced session defaults | [x] | Done | `SessionBootstrap` refuses `standard_conforming_strings=off` under forced defaults (`SessionBootstrap.java:35-38`) |
| C6.2 trust auth "(unit)" label | corrected | Accurate | no trust-auth IT exists; mock-server only (tracked N1.18) |

### Phases 9-14 (pull stream, codecs, extended query, cache, txns, cancel)

Verdict: **done in core**; the two historical High bugs (A7-F1/F2 type-OID
promotion) are genuinely fixed and well-tested.

| Item | Claimed | Actual | Evidence |
| --- | --- | --- | --- |
| C9.3 error/aborted-state handling | [x] | Done | `PullResultStream.completeAndRelease`/`drainToReadyForQuery` capture trailing multi-statement errors (N1.11) and throw after release |
| C10.4/C10.5 scalar + temporal codecs | [x] | Done, one behavior gap open | binary numeric incl. base-10000 long fast path; NaN/Infinity throw from both text and binary decode (`ScalarCodecs.java:314,337`) -- the A12-M7 getString gap is open and now amplified (Finding 2) |
| C11.2 portals + fetch size | [x] | Done | `ExtendedQueryResultStream.onPortalSuspended` re-Executes + Flush; deferred Sync at drain |
| C11.4 pipelining | half | Accurate | windowed `executeBatch` exists (`CoreConnection.java:505-620`); no general pipelining API |
| C12.2 cache: key = SQL+types+search_path | [x] | Done | `CoreConnection.java:276-343` encode-once, OIDs into key and promoted Parse; `StatementCacheParameterTypeTest` observes Parse frames on a mock server (high-quality pin) |
| C12.2 0A000 re-prepare | [x] w/ open residual | Residual confirmed open | `CoreConnection.java:295-301` retries without checking `transactionStatus != FAILED` (A12-M9) |
| C13.x transactions/savepoints | [x] | Spot-verified done | autocommit BEGIN insertion, FAILED-state gating, autosave |
| C14.1/C14.2 cancel + timeouts | [x] | Done, with the open A12-H2/M12 | TLS cancel side connection real (`Cancellation.java:56-80`); connected-host targeting real; timer-thread blocking I/O and disarm race still open (Findings 5, 12) |

### Phases 15-24 (lifecycle, poolers, COPY, NOTIFY, LO, multihost, JDBC, release)

Verdict: **broadly done through the MVP cut line and beyond**, matching the
plan's own status section; the open items (C17.3, C21.x, C23.15, C24.1/3/5-8)
are correctly open. The JDBC layer is real and wide (scrollable/updatable RS,
XA with xid tracking, CallableStatement function form, read-side
Blob/Clob/Array/SQLXML/Struct). New since analysis-012 and NOT yet reflected
in the plan:

| Change (git log, Jul 9) | Plan status | Actual |
| --- | --- | --- |
| Buffered default result sets (d9e7a63) | absent from plan and ADR-0005 | Shipped; default fetchSize=0 now materializes via `MaterializedResultStream.drain` (`PgStatement.java:145-150`) -- see Findings 1, 2, 10, 13 |
| maxRows caps the materialized drain | N1.17 A12-M15 still `[ ]` | **Fixed in code** (`drain(stream, maxRows)`, `MaterializedResultStream.java:63-77`) -- flip the maxRows half; the fetchSize half is moot on that branch |
| Transaction boundaries close open streaming cursors (52491c6) | absent | Shipped (`PgConnection.java:230-300`, `trackStreamingResult`) |
| Honest pgjdbc-suite baseline (4fe3f3e) | overall.md:1994 still says 0 failures | Committed baseline says 2844 failures (Finding 3) |
| Hibernate compat suite H1-H10 (14 commits) | tracked only in `docs/plans/test-vs-hibernate.md` | Baseline committed: 16030 tests, 13546 pass, 278 fail, 1950 skip, 256 known-incompatible |
| loginTimeout: spent-deadline stops ssl-prefer retry; fractional seconds (7719165) | absent | Shipped, regression-tested per commit message |
| User SocketFactory for plain TCP (b15455a) | absent | Shipped |
| prepareThreshold<0 pgjdbc semantics in compat (7d63e66/7b8f303) | absent | Shipped |

### N1-N8 status vs plan

- **N1**: matches the plan -- open items are exactly N1.6 (CI), the N1.16
  residuals (A9-F4 setShort/setByte confirmed open at
  `PgPreparedStatement.java:277-284`), N1.17 (all spot-checked items
  confirmed open except A12-M15's maxRows half, fixed), N1.18 (untested
  surfaces, confirmed by absence of the named tests).
- **N2**: matches the plan; done in code and unit tests, uninsured by CI.
- **N3**: matches; the "primary metadata" rename is accurate.
- **N4**: **materially worse than the plan says.** The honest baseline
  replaces "0 failures / 178 excluded classes" with "2844 failures / 103
  excluded files"; the failure clusters (KNOWN-FAILURES.md) are the real N4
  backlog: refcursor-as-ResultSet (1536), batch failure semantics (194),
  quoting matrix (144), metadata (96), dates (96), PGobject get/set (78).
  No refcursor support exists anywhere in core or jdbc (grep-confirmed).
- **N5**: the engineering items (pipelined batch, both rewrites, zero-copy
  framing, binary decoders, the P2-P11 allocation tasks) are all real in
  code. The *narrative* ("read-side allocation already lower") is now false
  per the fresh run; the JMH micro-harness remains absent (zero JMH
  references in the tree). See section 8.
- **N6/N7/N8**: not started, as stated (N7.1 reproducible timestamp is set).

## 4. Findings (ranked)

Severity reflects blast radius on the stated goals (correct > compatible >
fast). CONFIRMED = traced through code with a concrete failure path;
PLAUSIBLE = strongly indicated, not fully traced.

**F1. High, CONFIRMED (new).** Default-path `getString` serves
`Object.toString()` of the decoded value, producing wrong or garbage text.
`PgStatement.java:145-150` routes every forward-only fetchSize=0 result
through `MaterializedResultStream.drain` (`MaterializedResultStream.java:
63-77`), which stores `row.getObject(c)` per column; `MaterializedRow
.getString` (`MaterializedResultStream.java:224-226`) then returns
`value.toString()`. Failure scenarios (all on a plain
`stmt.executeQuery(...)` / default `PreparedStatement`):
  - `SELECT repeat('ab',4)::bytea` -> `getString(1)` returns `"[B@<hash>"`
    (Object.toString of byte[]). The live streaming path returns the `\x`
    hex literal (`SimpleRow.java:54-68`), so behavior differs by fetchSize.
  - `SELECT now()::timestamp` -> `"2026-07-10T10:00"` ('T' separator,
    seconds dropped when zero) where pgjdbc and the streaming path give
    `"2026-07-10 10:00:00"`. This alone will break a large class of ported
    apps and is a likely contributor to the 96 DateTest failures in the
    honest pgjdbc-suite baseline.
  - `SELECT true` -> `"true"` (pgjdbc: `"t"`); `SELECT 1e10::float8` ->
    `"1.0E10"` (server text: `10000000000`).
Fix direction: store copied raw column bytes + per-column format in the
materialized row and decode lazily through the same codec paths `SimpleRow`
uses (see F13 -- the same change is the top performance fix).

**F2. High, CONFIRMED (new).** Eager whole-row decode makes one undecodable
column fatal to the entire query on the default path. `drain` calls
`getObject` on every column of every row; `SimpleRow.getObject`
(`SimpleRow.java:238-245`) decodes via the column codec, and the numeric
codec throws on NaN/Infinity in both text and binary
(`ScalarCodecs.java:310-315, 335-338`). Failure scenario:
`stmt.executeQuery("SELECT 'NaN'::numeric")` throws
`PgException: numeric value NaN has no BigDecimal representation` from
`executeQuery` itself; the row is unreachable even for `getString`. pgjdbc
returns the row ("NaN" from getString, Double.NaN from getDouble). The same
amplification applies to any per-column decode error (money under non-C
lc_monetary, interval hour overflow -- both A12-LOW items that used to be
avoidable by not reading the column). This also subsumes/aggravates A12-M7.
Fix direction: same as F1 (lazy decode); independently, give numeric
NaN/Infinity a non-throwing getString/getObject representation.

**F3. High, CONFIRMED (carried + escalated doc drift).** The master plan's
pgjdbc-parity claim is based on an invalidated measurement.
`docs/plans/overall.md:1994-2000` still states the baseline is "3821/3865
test cases passing with 0 failures ... 178 test classes never compile". The
Jul 9 identity-guard commit (4fe3f3e / 9ab6bb9) proved those runs executed
real pgjdbc classes; the committed honest baseline
(`compat-suites/pgjdbc/baselines/REL42.7.13.json`,
`compat-suites/pgjdbc/KNOWN-FAILURES.md:1-12`) is 7093 -> 4195 passed /
**2844 failed** / 54 skipped across 145 runnable files, 103 excluded.
Consequence: anyone sequencing N4 from overall.md will budget for an
exclusion burn-down when the actual work is a 2844-failure burn-down led by
refcursor support (1536 tests; `getObject` on a refcursor column must FETCH
from the named portal and return a ResultSet -- nothing implements this,
grep-confirmed across core and jdbc). Fix direction: rewrite N4.7 around the
honest baseline and its ranked clusters; make the failure count the metric.

**F4. High, CONFIRMED (carried, correctly open in plan = A12-H1/N1.6).** CI
has never executed. `.github/workflows/ci.yml` exists and is plausible; no
hosted run has ever validated it. Every "tested" claim in the plan --
including the non-pinning proof and the TLS/security matrices -- is manual-
discipline-insured only. This remains the highest-leverage single action.

**F5. High, CONFIRMED (carried, open = A12-H2).** The process-wide timeout
scheduler performs blocking network I/O on its single thread.
`QueryTimers.java:17-21` (one daemon thread) runs the timer action;
`CoreConnection.armQueryTimeout` (`CoreConnection.java:761-777`) makes that
action `cancel()`, which opens a TCP/TLS side connection
(`Cancellation.java:44-62`) -- and for Unix sockets connects with **no
timeout at all** (`Cancellation.java:46`). Failure scenario: one hung cancel
target (blackholed host, dead proxy) stalls the only timer thread; every
query timeout and login deadline JVM-wide is delayed or never fires. Fix:
the timer task should only spawn a virtual thread that performs the cancel;
bound the Unix connect.

**F6. High, CONFIRMED (carried, open = A12-H3).** JDBC `getObject` returns
java.time types for temporal columns. `PgResultSet.java:413-422` returns the
codec's natural value; JDBC Appendix B and pgjdbc return
`java.sql.Timestamp`/`Date`/`Time`. Ported code doing
`(Timestamp) rs.getObject(i)` throws ClassCastException. Feeds directly
into the 2844-failure baseline (GetObject310Test and friends). Note the
materialized default path stores these same java.time objects, so F1 and F6
must be fixed with one coherent per-OID mapping.

**F7. Medium, CONFIRMED (new).** Strict layering (N4.4, checked `[x]` with
"no protocol reference left in jdbc source") has regressed.
`pg-java-jdbc/.../PgResultSet.java:7` imports
`com.jackdb.pgjava.protocol.Oids` (used at `:391` for the BYTEA check) even
though `core.Oids.BYTEA` exists (`core/Oids.java:21`); the jdbc
`module-info.java` javadoc asserting zero protocol references is now false
(it compiles only because core is `requires transitive protocol`).
Separately, `pg-java-pgjdbc-compat/.../PgConnectionImpl.java:6` imports
`protocol.message.BackendKeyData` (used at `:64` for `getBackendPID`),
skipping two layers. Small mechanical fixes; the point is the guard is
missing -- nothing (test or enforcer rule) prevents the regression the plan
says was resolved.

**F8. Medium, CONFIRMED (carried, open = A12-H4).** Unchecked exception
escapes the JDBC boundary for unknown escape clauses. `SqlParser.java:300`
throws `IllegalArgumentException("unsupported JDBC escape clause...")`;
`PgConnection.nativeSQL` (`PgConnection.java:212-214`) and the
PreparedStatement construction path do not wrap it. `conn.prepareStatement
("{limit 10}")` crashes with IAE instead of SQLException.

**F9. Medium, CONFIRMED (new).** fetchSize>0 streams even under autocommit,
diverging from pgjdbc and re-introducing the interleaving failure the Jul 9
change fixed. `PgStatement.java:145-147` materializes only when
`fetchSize == 0` (or scroll/updatable); pgjdbc uses cursor mode only when
autocommit is OFF (plus forward-only + fetchSize>0). Failure scenario: a
ported app sets `fetchSize(50)` under autocommit (harmless hint in pgjdbc),
opens a ResultSet, then runs a second statement on the same connection ->
pg-java throws "connection is busy" where pgjdbc works. Also, under
autocommit the streaming cursor has no transaction boundary to auto-close
it, so `trackStreamingResult` never fires. Fix: gate the streaming branch on
`!autoCommit`, matching pgjdbc, or document the divergence in the
conformance matrix and compat docs.

**F10. Medium, CONFIRMED (carried, open = A12-M6, ADR-0010 violation).**
Auth secrets persist in the reusable outbound encoder buffer.
`PgWriteBuffer.reset()` (`PgWriteBuffer.java:61-66`) zeroes nothing;
cleartext/MD5 `PasswordMessage` bytes stay in the per-connection array until
overwritten by later traffic. The ADR-0010 status note tracks it (N1.17);
still open.

**F11. Medium, CONFIRMED (carried cluster, all open as the plan says --
spot-verified individually):**
  - A12-M9: 0A000 re-prepare retries inside a FAILED transaction
    (`CoreConnection.java:295-301` has no transaction-status check) -> the
    retry fails 25P02 and masks the original error.
  - A12-M10: `DEALLOCATE ALL` is invisible to the cache
    (`SessionCommands.java:45-62` matches only discard/set/reset) -> next
    cached execute fails 26000, unrecovered.
  - A12-M11: `executeBatch` sets `busy = true` (`CoreConnection.java:525`)
    with no unbusy-on-encode-failure guard; the write-through `Deferred`
    encodes at `channel.append(new Bind(...))` time, so a codec throw
    mid-window leaves an idle connection permanently busy.
  - A12-M12: query-timeout disarm is `future.cancel(false)`
    (`CoreConnection.java:776`); an in-flight cancel task can land its
    CancelRequest on the NEXT query (57014 on innocent work).
  - A12-M13: compat `Driver` static block installs a JVM-global exception
    factory (`org/postgresql/Driver.java:77`), flattening native-driver
    SQLException subtypes for every connection in the JVM once anything
    loads `org.postgresql.Driver`.
  - A12-M14: Calendar-parameterized getters/setters ignore the Calendar
    (`PgResultSet.java:560-573` delegate to the no-Calendar forms).
  - A12-M17: the background listener thread mutates `warnings` (plain
    ArrayList) and `runtimeParameters` (LinkedHashMap) via
    `onNotice`/`applyParameterStatus` (`CoreConnection.java:1355-1357,
    1395-1398`) while the owner thread may read them ->
    ConcurrentModificationException / torn reads.
  - A9-F4: `setShort`/`setByte` bind as int4
    (`PgPreparedStatement.java:277-284` cast to int), observable with
    overloaded `f(smallint)`/`f(integer)`.

**F12. Medium, PLAUSIBLE (new).** Materialized-path type conversions are a
second, divergent conversion matrix. Beyond getString (F1):
`MaterializedRow.getBytes` returns silently-null for any non-byte[] value
(`MaterializedResultStream.java:326-329`) where the live core path was just
changed to REJECT non-binary types (commit d39cd83); `getBoolean` accepts
any `Number != 0` as true where `SimpleRow.getBoolean` accepts only the
PostgreSQL token set (`SimpleRow.java:86-96`). Today the JDBC layer happens
to shield the getBytes case (OID-gated at `PgResultSet.java:391`), but two
Row implementations with different conversion semantics behind one interface
is a defect factory. Fix direction folds into F1/F13 (one Row over raw
bytes, one conversion matrix).

**F13. Medium (performance-regression), CONFIRMED by the supplied run.** The
materialize-by-default change traded away the read-side allocation lead and
the plan does not know it. `overall.md` N5.1 ("read-side allocation already
lower, 69-75% bytes/op", from the 2026-07-08 run) vs the fresh run:
select-1 114%, select-by-id 147%, select-rows 114%, prepared 157%, types
313% of pgjdbc bytes/op; types throughput fell to 93%. Mechanism (traced):
per row the drain allocates one `Object[]` + one boxed/decoded object per
column + ArrayList growth, and decodes columns the workload never reads;
pgjdbc's default materialization stores raw `byte[][]` per row and decodes
lazily per getter. See section 8 for the fix.

**F14. Low cluster, CONFIRMED present (carried A12-LOW; spot-verified):**
SNI suppressed for any hostname starting with a digit
(`TlsContexts.java:92-99` -- `1and1.example.com` gets no SNI);
`PasswordMessage` writes password bytes with no embedded-NUL check
(`PasswordMessage.java:20-24`) unlike every other C-string writer;
`PgWriteBuffer.writeBytes` bounds check `offset + len > src.length` can
overflow int (`PgWriteBuffer.java:96-98`); `FrameReader.ensureWritable` fast
path `end + additional` can overflow near 2 GiB (`FrameReader.java:214`);
`PgDriverTest` mutates the DriverManager registry without `@Isolated`
(`PgDriverTest.java:82,139-140`, an AGENTS.md violation).

## 5. ADR assumption validation

| ADR | Assumption (one line) | Verdict | Evidence |
| --- | --- | --- | --- |
| 0001 I/O model | Blocking code on virtual threads; codecs sans-I/O; never synchronized across I/O | HOLDS | zero `synchronized` in main I/O paths (swept); parkNanos poll in UnixSocketTransport chosen specifically to avoid Selector pinning; `VirtualThreadPinningIT` exists (unverified in CI). One violation of spirit: the timer thread does blocking I/O (F5). |
| 0002 module boundaries | jdbc -> core -> protocol strict; protocol zero-dep | AT RISK | protocol zero-dep verified by standalone javac; but jdbc imports protocol.Oids again and compat imports protocol.message.BackendKeyData (F7); no enforcement mechanism exists. |
| 0003 testing strategy | Golden fixtures ground-truth; mock server; negative TLS matrix; CI matrix | AT RISK | mock server excellent; fixtures still spec-derived (self-admitted); TLS negative matrix largely untested (N1.18); the whole strategy is uninsured -- CI never ran (F4). |
| 0004 compatibility contract | 3.0 default, 3.2 opt-in, variable BackendKeyData, capability gating to 9.1 | HOLDS | version-aware CancelRequest + raw-key preservation verified; two-tier support contract documented after A7-F10. |
| 0005 pull-first streaming | Pull cursor is THE primitive; JDBC maps on it with no whole-result buffering | OUTGROWN | the core cursor is coherent and well-built, but since Jul 9 the JDBC DEFAULT materializes whole results (`PgStatement.java:145-150`); the ADR's central JDBC-mapping claim is now false and undocumented (F1/F2/F13 all live in the gap). |
| 0006 public native API | Deliberate, idiomatic, stable-looking surface | AT RISK | the de-facto public API is the concrete 1587-line `CoreConnection` (plan's own P3 note agrees); protocol types are on the public surface via `requires transitive` (`core/module-info.java:10`); the interfaces exist but the class is what users hold. |
| 0007 exceptions | Unchecked PgException tree; JDBC maps to SQLException subtypes | HOLDS w/ caveats | tree present and SQLSTATE-derived; A12-H4 lets IAE escape (F8) and A12-M13 flattens subtypes JVM-wide when compat loads (F11). |
| 0008 buffers | Heap buffers, pre-read message cap (1 GiB default), shrink-on-idle, per-value policy cap | HOLDS | all four verified in FrameReader/PgWriteBuffer/PullResultStream (`FrameReader.java:133-146,180-194`; `PgWriteBuffer.java:61-66`; `PullResultStream.java:189-213`). |
| 0009 TLS | Full sslmode spectrum, ssl=true=verify-full, direct TLS gated, channel binding, documented-insecure prefer default | HOLDS (as documented) | mode-to-trust-manager mapping (`TlsContexts.java:56-66`), ALPN for direct, require-mode channel-binding downgrade protection (`ScramAuthentication.java:104-129`), plaintext-password WARN (N2.12). The default is insecure by explicit, documented product choice. Test coverage for the negative matrix is the gap, not the code. |
| 0010 secrets | Clearable at boundaries, cleared after use, never logged | AT RISK | Secret lifecycle, SCRAM cleanup hook, redaction all real; the "clear outbound auth buffers after flush" clause is VIOLATED (F10, tracked). |
| 0011 types | Forced UTF8/ISO defaults; conservative binary; cache invalidation | HOLDS mostly | forced defaults + scs=off refusal verified; binary policy per-codec `preferredFormat`; A12-M8 (U+FFFD silent decode via `PgEncodings.java:16-22` UTF-8 fallback) contradicts fail-loudly and is open. |
| 0012 prepared statements | Key = SQL + param types + search_path; threshold; 0A000 re-prepare | HOLDS | the historically violated key contract now genuinely holds (`CoreConnection.java:276-343`); M9/M10 edge gaps open (F11). |
| 0013 poolers | Pooler-compatible mode + PgBouncer coverage | HOLDS | query-mode knob + PgBouncer ITs exist (`AbstractPgBouncerIT` + suites); unverified in CI. |
| 0014/0015/0016/0017/0018 | batch rewrites, URL arbitration, JSON, composites | HOLDS | rewrites + arbitration implemented and tested; spot-verified. |

## 6. What is left to do (sequenced)

### (a) To honestly reach the MVP cut line

The MVP is code-complete; what stands between here and a defensible "first
useful release" is verification plus the two fresh regressions:

1. **Fix F1/F2 (materialized row fidelity + eager decode)** -- one change:
   raw-bytes materialization with lazy decode. Blocks everything; it is on
   the default path of every JDBC query.
2. **CI first green run (N1.6/C0.9)** -- push to a hosted remote, run the
   PG 14-18 matrix + PgBouncer job. No dependencies; unblocks trust in all
   other items.
3. **F5 (timer thread)** -- small, high blast radius; virtual-thread the
   cancel action, bound the Unix connect.
4. **F8 (IAE escape)** -- one wrap site + a decision on `{limit}`.
5. **N1.18 verification sweep** -- DataSource functional test, metadata
   catalog ITs, XA/pooled ring, TLS negative matrix, trust-auth and
   unix-socket ITs. Test-only work; parallelizable.
6. **F10, F11 cluster (M6, M9-M12, M17, A9-F4)** -- each is small and
   locally testable; M11/M12 guard the batch/timeout machinery that N5
   depends on.

### (b) To reach pgjdbc drop-in (N4)

Work the honest baseline's clusters largest-first (KNOWN-FAILURES.md):

1. **Refcursor -> ResultSet** (1536 tests): `getObject` on a refcursor
   column must issue `FETCH ALL IN "<name>"` on the same connection and
   wrap the result. Depends on nothing; the materialized model (post-F1
   fix) actually makes this easy since the connection returns to idle.
2. **F6 getObject temporal remap + A12-M14 Calendar variants** (feeds
   GetObject310Test, DateTest, TimestampTest clusters). Must be designed
   together with the F1 fix (one OID -> JDBC-class mapping).
3. **Batch failure semantics** (194 tests): per-statement update counts and
   EXECUTE_FAILED arrays in BatchUpdateException to pgjdbc's shape.
4. **Quoting matrix** (144 tests): triage QuotationTest; likely lexer or
   parameter-splice differences.
5. **F9 fetchSize-under-autocommit gating**; LO-backed Blob/Clob
   (A12-M16); `getMoreResults` multi-result (N3.4); remaining PGConnection
   stubs (N4.3: addDataType, prepare-threshold accessors, default fetch
   size); statement-scoped warnings; A12-M13 factory scoping.
6. Keep the identity guard and refresh the baseline on every win; the
   metric is the failure count, not the exclusion count.

### (c) To reach "best driver" (N5-N7)

See section 8 for the performance program. Beyond it: N5.1 JMH
micro-harness (nothing exists today; commit it before further tuning), N5.6
value-level differential harness, then N6 observability/pipelining
ergonomics on the event SPI, then N7 release engineering. N6 remains
correctly deferred: do not start it before the F1-class regressions and CI
land, per the plan's own "trust before flash" rule.

## 7. Recommended plan edits (specific)

1. `overall.md:1994-2000` (N4.7): replace the "3821/3865, 0 failures, 178
   excluded classes" paragraph with the honest baseline (7093 -> 4195 /
   2844 / 54; 103 excluded files; identity guard now enforced) and the
   ranked failure clusters; restate the metric as the failure count.
2. ADR-0005 + `overall.md:200-204`: add a status note that the JDBC layer
   materializes default (fetchSize=0) forward-only results as of d9e7a63,
   why (JDBC interleaving contract, pgjdbc parity), and that streaming
   remains the core primitive and the JDBC opt-in. Record the F1/F2
   regressions against it until fixed.
3. N5.1 "Current picture": replace the "read-side allocation already lower
   (69-75%)" narrative with the 2026-07-10 numbers (all workloads except
   COPY now allocate more than pgjdbc; types throughput 93%); attribute the
   regression to the materialized drain pending the F13 fix.
4. N1.17 A12-M15: mark the maxRows half RESOLVED (materialized drain caps
   at `MaterializedResultStream.java:63-77`, per d9e7a63); note the
   fetchSize half is not applicable on the materialized branch.
5. N4.4 / N1.12 F8: reopen with a note -- `PgResultSet.java:7` imports
   protocol.Oids again and compat's `PgConnectionImpl.java:6` imports
   protocol.message.BackendKeyData; add an enforcement guard (an
   ArchUnit-style test or an enforcer banned-import rule) so it cannot
   drift a third time.
6. Add the Jul 9 shipped-but-unplanned items to their phases: buffered
   default result sets + streaming-cursor close at transaction boundaries
   (C23.6/C23.7 notes), fractional loginTimeout + spent-deadline retry stop
   (C14.2 note), user SocketFactory (C5.6 note), compat negative
   prepareThreshold (N4 note), and a pointer from N4.7 to
   `docs/plans/test-vs-hibernate.md` with the committed Hibernate baseline.
7. Add new tracked items for F1, F2, F9, and F12 (suggested: N1.19,
   "materialized-result fidelity cluster"), positioned at the top of the
   priority queue next to N1.6.
8. `docs/plans/overall.md:520` snapshot header: the "~1,469 tests, 0
   failures" figure predates roughly 40 commits including the whole
   materialize change; either refresh after the next green run or date-
   scope the claim.

## 8. Performance: the path to "faster than pgjdbc" (N5/N6)

What the fresh run says, read against the code:

- **Throughput**: selects are a real win (select-rows +15%, single-round-trip
  paths +2-8%) -- the zero-copy framing, reused DataRow flyweight, and
  send-path fusion are paying off. The losses are types (93%), batch-insert
  (91-94% default, 94% rewrite vs pgjdbc's own rewrite), and both compat
  columns trail native by the proxy/wrapper overhead.
- **Allocation**: pg-java now allocates more than pgjdbc on every non-COPY
  workload; writes were already known-behind (~2-2.8x) but reads regressed
  from a documented lead (69-75%) to a deficit (114-148%). COPY remains a
  3x allocation win (276 vs 866 bytes/op) -- evidence the underlying
  zero-copy machinery is genuinely better when the JDBC adapter stays out
  of the way.

Ranked program, highest expected value first:

1. **Raw-bytes materialization (fixes F1/F2/F12/F13 at once).** Replace
   `List<Object[]>` of decoded objects with per-row copied column bytes +
   the format vector (pgjdbc's model), decoding lazily through the same
   codec used by `SimpleRow`. Two layouts worth benchmarking: (a) byte[][]
   per row (simple, pgjdbc-equivalent); (b) one slab byte[] per row copied
   straight from the DataRow payload plus the (offset,length) int[] --
   layout (b) is 2 allocations/row regardless of width and is what the
   existing flyweight already computes (`DataRow.readFrom`). Expected
   effect: restores the read-side allocation lead, removes eager decode of
   unread columns (the types workload decodes 9 columns; layout (b) decodes
   only what the getters touch), and makes getString/getObject go through
   one conversion matrix.
2. **Cache the pipelined batch statement across executeBatch calls.** Each
   `executeBatch` parses a fresh `"pgjava_b" + counter` statement and closes
   it (`CoreConnection.java:533-534, 588-590`); pgjdbc reuses its named
   statement across calls past the threshold. The plan already names this
   as the remaining batch gap; the fresh run prices it at ~9% throughput
   plus a Parse/Close per call. Route batch statements through the existing
   prepared-statement cache (key already includes the OID profile).
3. **Statement-held encode state (the write-side 2-2.8x).** Per execute the
   driver allocates the `Resolved` quad (int[] typeOids, Object[] slots,
   Codec[] codecs, int[] formats), a `Deferred` record, a `Bind` record,
   the result stream, and a summary. pgjdbc reuses per-statement arrays.
   Since a `PgPreparedStatement` already owns fixed-size `parameters[]` /
   `bound[]`, let it own the resolved arrays too and re-resolve in place;
   thread a reusable encode context into `ParameterEncoder`. Target: cut
   insert/update bytes/op (currently 259%/248% of pgjdbc) roughly in half.
4. **JMH micro-harness (N5.1) before anything else lands.** Nothing exists;
   every claim above should be priced per-path (decode per type, execute
   overhead, drain cost) rather than only through the macro bench. The
   macro bench is good but conflates driver and adapter effects -- exactly
   how the read-side regression slipped in unnoticed for a day.
5. **Types workload specifics (93%).** After (1), profile the remaining
   conversions: `getTimestamp` OffsetDateTime->Timestamp, `getArray`
   PgArray wrapper + List boxing, json/uuid getString. Consider primitive
   int[] fast paths for int-array columns and a text-passthrough for
   json/uuid getString (both are pure wins under layout (b) since the raw
   bytes are retained).
6. **Guard the win: allocation gates in CI.** Once (1)-(3) land, commit the
   bench numbers and add a coarse bytes/op regression gate to the bench
   harness so the next contract-driven JDBC change cannot silently trade
   allocation away again.
7. **Longer term (N6-adjacent):** the general pipelining API (C11.4's open
   half) is the structural speed feature pgjdbc cannot match cleanly;
   the windowed batch executor already contains the hard parts
   (error-boundary windows, byte budget) and should be generalized rather
   than re-implemented.
