# pg-java: Analysis (round 5)

Status: review snapshot as of 2026-07-03 (branch master, 123 commits since round 4).

Method: source review focused on (a) the post-analysis-004 work (the N5 perf
commits, binary decoders, compat vendor ring), (b) the areas prior rounds never
audited deeply (COPY, large objects, CallableStatement, batch, catalog metadata,
pooled connections), and (c) re-verification of the open-gaps inventory. Unlike
rounds 1-4, this round **ran the build**: `mvn -DskipITs clean verify` is green
across all five modules, including the Spotless, ASCII, and JaCoCo gates.
Integration tests were not run (Docker matrix out of scope here).

---

## 1. Verdict

The driver has crossed from "substantially complete with known bugs" to
"code-correct with process debt." Every Critical/High finding from round 4 is
verified fixed in code, the new zero-copy/binary hot-path work survived an
adversarial review of exactly the risks it introduces (buffer aliasing, encoder
reentrancy, epoch math), and this round's fresh sweep of the least-audited
corners found only medium/low defects. What now separates pg-java from "best
Java driver for Postgres" is not correctness -- it is CI, benchmarks, tests in
the untested corners, the batch/pipelining performance gap, and the fact that
nothing is published for anyone to use.

## 2. What's good

- **The round-4 fix record is real.** All 18 findings (F1 data-loss swallow, F2
  overflow DoS, F6 search_path cache, F7/F8 cancel/timeout, F9 oid, F10
  listener, F11 XA xid, F13 PSQLException wiring, ...) are resolved in code with
  tests, and the plan/ADR text was corrected where the promise, not the code,
  was wrong. The dispositions recorded in `docs/plans/overall.md` match the
  source.
- **The new perf work is sound, not just fast.** Frame-as-view (c24b4d1) does
  not leak: retained messages (RowDescription, ParameterStatus,
  NotificationResponse) decode into Strings, only the transient DataRow views
  the shared buffer, and `Frame.payload()` copies defensively. DataRow's compact
  payload-view offset math and NULL (-1) handling are correct. The reused
  outbound encoder has no reentrancy hazard (cancel uses a fresh transport and
  the static encoder; `reset()` recovers from mid-write failure). Binary
  date/time/timestamp epoch math (PG epoch, negative micros, infinity
  sentinels) is correct across PG's full value ranges.
- **Security posture matches the docs now.** 1 GiB default message cap, the
  FrameReader overflow fixed, per-value cap wired, plugin loader hardened
  (no class-init before type check, no URL sourcing), disclosure WARNs at the
  moment a plaintext credential would cross the wire, SCRAM secret zeroing on
  all exit paths. ADR-0009 honestly describes the libpq-parity `prefer` default
  instead of claiming "secure by default."
- **Discipline held under velocity.** 123 commits in two days, and: zero
  `synchronized`, ASCII/format/coverage gates enforced in the build, plan
  checkboxes annotated with corrections rather than silently flipped,
  deferrals tracked in `docs/follow-up.md` with file:line pointers. The unit
  suite passes clean.
- **Breadth is nearly there.** Arrays/ranges/interval binding, binary results
  on the prepared path, full primary DatabaseMetaData queries, XA with real
  2PC, updatable/scrollable result sets, COPY, LISTEN/NOTIFY, the pgjdbc
  vendor-extension ring (PGConnection/PGobject/geometric/CopyManager/
  LargeObjectManager) all exist and the load-bearing paths are tested.

## 3. What's bad

### New findings this round (none Critical; fix as a cluster)

- **F1 (Medium) -- INOUT parameters silently mishandled.** *(RESOLVED: only a
  registered-and-unbound (OUT-only) index is omitted from the call arguments
  now, so a bound INOUT value is sent; unit: PgCallableStatementTest.)*
  `PgCallableStatement.inArguments()` (pg-java-jdbc, :89-101) excludes every
  registered OUT index from the argument list, but an INOUT parameter is both
  registered and bound -- its input value is never sent, so the call binds the
  wrong arguments. CallableStatement has zero tests.
- **F2 (Medium) -- batch not cleared on failure.** *(RESOLVED: both
  executeLargeBatch paths clear the batch in a finally, so a retry after a
  caught BatchUpdateException cannot re-run executed entries; and the prepared
  path folds each entry's RETURNING rows into one batch-wide generated-keys
  result (surviving a mid-batch failure) instead of keeping only the last
  entry's. it: JdbcBatchIT.)* `PgStatement
  .executeLargeBatch` (:356-373) and `PgPreparedStatement.executeLargeBatch`
  (:630-650) clear the batch only after a fully successful loop. Catch the
  `BatchUpdateException` and call `executeBatch()` again -> the already-executed
  entries re-run (double INSERTs). pgjdbc clears in a finally. Related: after a
  batch, `getGeneratedKeys()` returns only the last entry's keys.
- **F3 (Medium) -- `time '24:00:00'` throws on the binary hot path.**
  *(RESOLVED: 24:00:00 maps to LocalTime.MAX (pgjdbc parity) on the binary,
  text, and timetz-text paths. unit: ScalarCodecsTest.)*
  `TemporalCodecs` (:133-135): 86400e6 micros exceeds `LocalTime.ofNanoOfDay`'s
  range. Legal PG value, undecodable (text path has the same limit); binary
  preference makes it the default failure mode now.
- **F4 (Low-Medium) -- large objects are 32-bit only.** *(RESOLVED: core
  PgLargeObject gained seek64/tell64 over lo_lseek64/lo_tell64 (PG 9.3+, all
  supported servers) and the compat LargeObject gained pgjdbc's
  seek64/tell64/size64. unit: LargeObjectsTest; it: LargeObjectsIT is the
  first functional LO round-trip coverage.)* `PgLargeObject`
  seek/tell use `lo_lseek`/`lo_tell`; no `lo_lseek64`/`lo_tell64`/`size64`
  path exists, so >2 GB LOs silently misreport size/position with no caller
  workaround. Still zero functional LO tests (constants test only).
- **F5 (Low-Medium) -- `getTypeInfo()` not sorted by DATA_TYPE**
  *(RESOLVED: rows are stably sorted by DATA_TYPE before being returned.
  unit: PgDatabaseMetaDataTest.)*
  (PgDatabaseMetaData :1176-1229), violating the JDBC spec ordering that
  type-mapping tools rely on.
- **F6 (Low) -- column-label lookup has no exact-case precedence.**
  *(RESOLVED: an exact-case map is consulted before the case-insensitive
  fallback, matching pgjdbc. unit: SimpleRowMetadataTest.)*
  `SimpleRowMetadata` (:58-69) lowercases first-wins; `SELECT a AS "ID", b AS
  "id"` resolves "id" to the wrong column vs pgjdbc's exact-match-first rule.
- **F7 (Low) -- `PgCopyOutStream.close()` marks a protocol-synced, reusable
  connection broken** after a clean error drain (:88-95). Wasteful for pools,
  not corrupting. *(RESOLVED: the close-drain catch no longer re-marks; a
  server error surfaced by failAndDrain leaves the connection synced and
  reusable, and transport/protocol failures were already marked broken at
  their site. it: CopyIT.)*
- Also noted (Low): the `PgResultSet.toDate` text fallback truncates wide/BC
  years (:370); pooled logical handles do not reset session state between
  handles (matches pgjdbc's contract -- document it, don't fix it).

### Structural debt (the actual gap to "best")

- **Still no CI.** Third consecutive round flagging it (N1.6). At 60+
  commits/day the manual local IT pass is the single point of failure for
  every guarantee this project makes. Nothing else on this list is trustworthy
  until it exists.
- **Perf work is landing unmeasured.** Two days of zero-copy/binary commits
  and still no JMH harness (N5.1) -- violating the plan's own "measure first,
  no vanity numbers" rule. No numbers exist to prove the N5.4/N5.5 work paid.
- **The tests are missing exactly where this round found bugs.** Zero tests:
  batch execution, CallableStatement, LO round-trips, DataSource.getConnection,
  mutual TLS/CRL/TLS-version pinning, SCRAM RFC vectors/forged-signature
  rejection, all real DatabaseMetaData catalog queries. This is not a
  coincidence; it is the causal pattern.
- **The biggest real-world perf gap vs pgjdbc is untouched:** executeBatch is
  one round-trip per entry (no pipelining C11.4/N5.2, no
  reWriteBatchedInserts N5.3).
- **Known JDBC holes:** `getMoreResults` hardcodes false; 11 DatabaseMetaData
  methods still shaped-empty; numeric/timestamptz/interval/arrays still
  text-format; jdbc still `requires` the protocol module (N4.4); wire corpus
  still lacks extended-query/COPY/SASL fixtures.
- **Nothing is published.** No Maven Central artifact, no docs site, no
  changelog. A driver nobody can depend on cannot be the best driver.

## 4. What to do next (in order)

1. **Stand up CI this week (N1.6).** A GitHub Actions unit job on push is an
   afternoon; the Testcontainers PG 14-18 + PgBouncer matrix can run on a
   schedule. Every subsequent item's value is multiplied by this.
2. **Fix the round-5 cluster (F1-F7 above).** All are small and local:
   clear-batch-in-finally + accumulate keys, include INOUT indices in
   `inArguments()`, special-case 24:00 (pgjdbc maps it), sort getTypeInfo,
   exact-case-first label map, add the `lo_*64` fastpath calls, don't
   mark-broken on the COPY OUT close drain.
3. **Pay the test debt in the bug-bearing corners:** batch (incl. failure
   semantics), CallableStatement OUT/INOUT, LO round-trip IT,
   `DataSource.getConnection`, SCRAM RFC 7677 vectors + a forged
   server-signature rejection, an `SslMaterials` client-cert/PKCS#8 unit test.
   Cheap insurance; several are follow-up.md items already scoped.
4. **Commit the JMH harness (N5.1) before any further perf work**, with the
   pgjdbc comparison baselines. Then quantify the already-landed N5.4/N5.5.
5. **Close the flagship gaps by user impact:** pipelined batch + insert
   rewrite (N5.2/N5.3 -- the headline benchmark vs pgjdbc), multiple result
   sets/getMoreResults (N3.4), the remaining 11 metadata methods, binary
   numeric/timestamptz.
6. **Start the release train (N7):** snapshot artifacts to Maven Central,
   minimal docs site, changelog. Adoption feedback is the only review that
   scales past these audit rounds.

## 5. Bottom line

Correctness debt: nearly retired -- one Medium cluster, no Criticals, fixes are
day-scale. Trust debt: unchanged and now the whole story -- no CI, no
benchmarks, no published artifact. The code has earned better process; give it
CI, numbers, and a version number.
