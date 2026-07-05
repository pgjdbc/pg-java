# 1. Executive summary

* Verdict: this is a serious, fast-moving pre-release driver, but it is not yet a shippable "best PostgreSQL driver for the JVM." The core architecture is mostly coherent. The JDBC and pgjdbc-compat surfaces are still incomplete and the plan is materially stale in both directions.
* The protocol layer is one of the better parts of the codebase. It has explicit length checks, overflow-safe frame sizing, shared-buffer framing, no I/O in protocol, and defensive payload access. Evidence: `pg-java-protocol/src/main/java/com/jackdb/pgjava/protocol/framing/FrameReader.java:128-159`, `pg-java-protocol/src/main/java/com/jackdb/pgjava/protocol/message/DataRow.java:23-40`.
* The build could not be executed in this environment because Maven is not installed and there is no Maven wrapper. `mvn -q clean install` failed with:

  ```text
  bash: line 3: mvn: command not found
  ```

  `mvn -q test` failed with:

  ```text
  bash: line 1: mvn: command not found
  ```

  Docker was also unavailable, so Testcontainers integration tests were not run here.
* The plan is not a reliable source of truth. Some items marked done are only partially done or explicitly contradicted by code, while some open items are actually implemented and tested. Examples: C19.1 says large-object coverage is missing, but `LargeObjectsIT` exists and exercises LO round trips; C23.13 says batch has no tests, but `JdbcBatchIT` exists; N5.3 is open, but the array batch rewrite is implemented and has an IT. Evidence: `docs/plans/overall.md:730-732`, `pg-java-core/src/test/java/com/jackdb/pgjava/core/it/LargeObjectsIT.java:17-21`, `docs/plans/overall.md:832-836`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/JdbcBatchIT.java:16-19`, `docs/plans/overall.md:1255-1255`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/BatchArrayRewriteIT.java:18-23`.
* Strict module layering is violated by design debt, not by accident. The JDBC module directly requires and imports the protocol module. That contradicts the stated `jdbc -> core -> protocol` rule. Evidence: `docs/plans/overall.md:40-43`, `AGENTS.md:74-77`, `pg-java-jdbc/src/main/java/module-info.java:8-11`.
* Security posture is honest in the later plan notes, but not "secure by default" in the plain-language sense. The default is still `sslmode=prefer`, which can fall back to plaintext and does not validate the server unless verify modes are selected. Evidence: `docs/plans/overall.md:66-67`, `docs/plans/overall.md:271-279`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:247-251`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/TlsContexts.java:17-22`.
* I found confirmed JDBC correctness bugs: rewritten array batch failures do not clear the batch; generated-key RETURNING rewrite still appends inside trailing comments; `setObject(..., Types.BOOLEAN)` silently coerces unrecognized strings to false; several length-taking stream methods ignore the provided length. Evidence below in Findings.
* The memory-limit story is improved, but ADR-0008 is still overstated. Message length is checked before buffering, but per-value length is checked only after the DataRow frame is already buffered. Evidence: `docs/plans/overall.md:240-246`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:181-205`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/SizeLimits.java:57-61`.
* Concurrency discipline is mostly good: no production `synchronized` hits were found in project-owned blocking I/O paths, and socket/TLS writes use `ReentrantLock`. The connection is still a single-threaded object with only narrow cross-thread exceptions for cancel and NOTIFY. Evidence: `AGENTS.md:20-22`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/transport/SocketTransport.java:23-34`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:44-50`.
* Prepared statement caching is useful but still not at the ADR level. ADR-0012 says cache keys include SQL, parameter types, and search_path; the current cache key uses SQL plus search_path only. Evidence: `docs/adr/ADR-0012-prepared-statement-and-query-mode-policy.md:20-25`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:227-235`.
* The "faster than pgjdbc" path is plausible but unproven. Several hot-path improvements landed, including direct reads into the framing buffer, shared frame views, reused outbound encoders, cached codec context, and batch array rewrite. But there is no JMH harness, no explicit pgjdbc comparison, no broad binary path, no pipelining, and no differential harness. Evidence: `docs/plans/overall.md:1249-1272`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/WireChannel.java:22-55`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:1088-1097`.
* The single biggest next fix is not a performance optimization. It is to make the plan and test gates truthful: restore plan accuracy, add a wrapper Maven path or require Maven in CI/dev setup, then fix the known JDBC semantic defects that can silently corrupt user expectations.

# 2. Scorecard

| Dimension     | Rating              | Justification                                                                                                                                                                                                                  |
| ------------- | ------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Correctness   | Adequate            | Protocol framing and core query paths are careful, but JDBC semantics still have confirmed defects in batch clearing, generated keys, boolean coercion, stream lengths, multiple results, and metadata gaps.                   |
| Concurrency   | Adequate            | Project-owned blocking I/O avoids `synchronized` and uses `ReentrantLock`; connection single-use discipline is explicit. Remaining risk is behavioral coverage around cancel/listen/query races and timeout state restoration. |
| Security      | Adequate            | TLS modes, channel binding, require_auth, secret clearing, and warnings exist. Defaults still allow unauthenticated TLS/plaintext fallback, so "secure by default" is not true without qualification.                          |
| Architecture  | Adequate            | Protocol/core split is good. JDBC directly depends on protocol, and compat is an expanding surface with unsupported pgjdbc methods.                                                                                            |
| Quality       | Adequate            | Style is clean, signal sweep is mostly docs/tests, and build gates exist. The plan is stale and some Javadocs are false.                                                                                                       |
| Test coverage | Unknown to Adequate | Many unit and IT classes exist, including real-server coverage. I could not run them here due missing Maven/Docker. Some critical paths remain untested or only version-gated.                                                 |
| Plan accuracy | Weak                | The plan has stale checkboxes, stale "coverage gap" notes, contradictions between phase items and N milestones, and open items that have since landed.                                                                         |

# 3. Plan vs. reality

## Build and exercise results

The repository has a plain Maven build, no `mvnw` wrapper, and an integration-test profile behind Failsafe. Evidence: `AGENTS.md:23-23`, `pom.xml:294-331`. In this environment, Maven is absent and Docker is absent, so neither unit nor integration tests could be executed.

Commands attempted:

```sh
mvn -q clean install
```

Result:

```text
bash: line 3: mvn: command not found
```

```sh
mvn -q test
```

Result:

```text
bash: line 1: mvn: command not found
```

Coverage left unverified by this run: all unit tests, all JaCoCo/Spotless/ASCII build gates, all Testcontainers integration tests, PostgreSQL version matrix, PgBouncer tests, TLS ITs, COPY/LO live behavior, JDBC ITs, and compat ITs.

## Claimed done and genuinely done

| Area                                        | Claimed status                           | Actual status                                                                          | Evidence                                                                                                                                                                           |
| ------------------------------------------- | ---------------------------------------- | -------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Protocol has no runtime deps                | Done by ADR/plan                         | Genuinely done. Protocol POM has only JUnit test dependency.                           | `docs/plans/overall.md:101-107`, `pg-java-protocol/pom.xml:18-24`                                                                                                                  |
| Core deps limited to protocol, SCRAM, SLF4J | Done by ADR/plan                         | Genuinely done, though not zero runtime dependency.                                    | `docs/plans/overall.md:103-107`, `pg-java-core/pom.xml:18-34`                                                                                                                      |
| Maven build gates                           | Claimed by N1.8/N1.9 and POM             | Genuinely configured, not executed here.                                               | `pom.xml:213-235`, `pom.xml:259-288`                                                                                                                                               |
| CI workflow written                         | Claimed open until hosted validation     | Genuinely present. Hosted green status not verifiable from tarball.                    | `.github/workflows/ci.yml:1-12`, `.github/workflows/ci.yml:32-64`                                                                                                                  |
| Frame overflow fix                          | Claimed done in history/plan             | Genuinely present. Frame length uses long and rejects typed overflow.                  | `pg-java-protocol/src/main/java/com/jackdb/pgjava/protocol/framing/FrameReader.java:141-147`                                                                                       |
| Query timeout armed before send             | Claimed done                             | Genuinely present. Timeout is armed before `channel.send`.                             | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:148-152`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:390-405`                   |
| Cancellation uses connected host            | Claimed done                             | Genuinely present. Cancel uses `connectedHost`, not first configured host.             | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:1048-1056`                                                                                                  |
| NOTIFY listener owns socket                 | Claimed done                             | Genuinely present. Queries are rejected while listening and listener uses a poll tick. | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:893-905`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:769-777`                   |
| Binary stable scalar path                   | Claimed partly done                      | Genuinely present for named prepared result path.                                      | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:326-350`, `docs/plans/overall.md:1112-1120`                                                                 |
| PgBouncer/pooler-compatible knob            | Claimed by ADR-0013                      | Genuinely present as config mode disabling named state.                                | `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:410-414`, `docs/pooler-compatibility.md:8-17`                                                           |
| Large-object live coverage                  | Plan stale in one place, but code has it | Genuinely present.                                                                     | `pg-java-core/src/test/java/com/jackdb/pgjava/core/it/LargeObjectsIT.java:17-21`, `pg-java-pgjdbc-compat/src/test/java/org/postgresql/largeobject/LargeObjectManagerIT.java:18-24` |

## Claimed done but incomplete, wrong, or untested

| Area                                  | Claimed status                                  | Actual status                                                                                                                                | Evidence                                                                                                                                                                                                    |
| ------------------------------------- | ----------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Strict layering                       | Guiding principle                               | Violated. JDBC directly requires protocol and imports protocol OIDs/status.                                                                  | `docs/plans/overall.md:40-43`, `pg-java-jdbc/src/main/java/module-info.java:8-11`                                                                                                                           |
| "Security by default"                 | Guiding principle                               | Overstated. Default is `sslmode=prefer` with fallback and no validation in encrypt-only modes.                                               | `docs/plans/overall.md:66-67`, `docs/plans/overall.md:271-279`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:247-251`                                                         |
| ADR-0008 pre-read per-value cap       | Claimed by ADR                                  | Violated for values. Per-value cap is checked after the DataRow frame is buffered.                                                           | `docs/plans/overall.md:240-246`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:181-205`                                                                                          |
| ADR-0012 cache key                    | Claimed SQL + parameter types + search_path     | Incomplete. Code keys by SQL + search_path only.                                                                                             | `docs/adr/ADR-0012-prepared-statement-and-query-mode-policy.md:20-25`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:233-235`                                                      |
| DatabaseMetaData full catalog queries | N3.3 says done with remaining secondary methods | Primary methods exist, but class Javadoc still says catalog methods are empty, and many secondary methods still return shaped-empty results. | `docs/plans/overall.md:1136-1142`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:13-18`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:1268-1290` |
| JDBC generated keys rewrite           | C23.11 marked done                              | Still has known trailing-comment bug in code and plan.                                                                                       | `docs/plans/overall.md:820-829`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:235-263`                                                                                               |
| JDBC batch correctness                | C23.13 marked done                              | Ordinary batches are covered, but array-rewrite failure path does not clear the batch.                                                       | `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:642-646`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:717-724`                                  |
| pgjdbc compat N4.3                    | In progress                                     | Still not drop-in. Several PGConnection methods throw unsupported exceptions.                                                                | `docs/plans/overall.md:1205-1226`, `pg-java-pgjdbc-compat/src/main/java/org/postgresql/PgConnectionImpl.java:143-176`                                                                                       |

## Done in code but not reflected accurately in the plan

| Area                      | Plan status                                    | Actual status                                                                                           | Evidence                                                                                                                                                                                                            |
| ------------------------- | ---------------------------------------------- | ------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| C19.1 large-object tests  | Plan says no automated tests                   | Core LO IT and compat LO IT exist.                                                                      | `docs/plans/overall.md:730-732`, `pg-java-core/src/test/java/com/jackdb/pgjava/core/it/LargeObjectsIT.java:17-21`, `pg-java-pgjdbc-compat/src/test/java/org/postgresql/largeobject/LargeObjectManagerIT.java:18-24` |
| C23.13 batch tests        | Plan says no automated tests                   | `JdbcBatchIT` exists and tests counts, failure clearing, generated keys.                                | `docs/plans/overall.md:832-836`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/JdbcBatchIT.java:16-19`                                                                                                      |
| N5.3 batch insert rewrite | Plan says open                                 | Array rewrite SPI, execution path, and IT exist.                                                        | `docs/plans/overall.md:1255-1255`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:697-724`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/BatchArrayRewriteIT.java:18-23`      |
| N5.7 hot-path items       | Plan lists already-landed tasks as future work | CodecContext cache and outbound encoder reuse are already present.                                      | `docs/plans/overall.md:1273-1282`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:1088-1097`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/WireChannel.java:22-40`                    |
| C24.2 and C24.4           | Phase 24 says open                             | N1.7/N1.9 say virtual-thread pinning test and JaCoCo gate landed; code/POM confirms at least structure. | `docs/plans/overall.md:862-864`, `docs/plans/overall.md:948-972`, `pom.xml:259-288`                                                                                                                                 |

## Phase-by-phase reconciliation through MVP

| Phase    | Plan claim                            | Actual verdict                                                                                                                     | Evidence                                                                                                                                                                 |
| -------- | ------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Phase 0  | Project hygiene, license, ASCII, CI   | Mostly done, but CI hosted-green status is not verifiable and no Maven wrapper exists.                                             | `docs/plans/overall.md:432-438`, `.github/workflows/ci.yml:32-64`, `docs/dependencies.md:15-41`                                                                          |
| Phase 1  | Skeleton/API conventions              | Mostly done. Modules exist and README calls APIs evolving.                                                                         | `pom.xml:23-29`, `README.md:26-37`                                                                                                                                       |
| Phase 2  | Protocol messages and golden fixtures | Partly done. Structured fixtures exist per plan, but plan admits they are spec-derived, not captured ground truth.                 | `docs/plans/overall.md:478-493`                                                                                                                                          |
| Phase 3  | Framing/buffers                       | Strong. Length validation and overflow checks are present.                                                                         | `pg-java-protocol/src/main/java/com/jackdb/pgjava/protocol/framing/FrameReader.java:128-159`                                                                             |
| Phase 4  | Config/URL/env                        | Appears adequate. SSL parsing and properties exist.                                                                                | `pg-java-core/src/main/java/com/jackdb/pgjava/core/ConnectionStringParser.java:227-235`                                                                                  |
| Phase 5  | Transport                             | Mostly done. Blocking socket transport with ReentrantLock and Unix socket support noted in plan.                                   | `docs/plans/overall.md:532-535`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/transport/SocketTransport.java:23-34`                                                |
| Phase 6  | Startup/session state                 | Mostly done. Session parameters and bootstrap exist; not exhaustively audited.                                                     | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:100-111`                                                                                          |
| Phase 7  | TLS                                   | Functional but not complete. Mutual TLS/CRL/SNI/min-max/custom-context testing gap remains.                                        | `docs/plans/overall.md:561-566`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/TlsContexts.java:15-22`                                                              |
| Phase 8  | Auth                                  | Good coverage by code structure; channelBinding=require now fails closed on non-SCRAM methods.                                     | `pg-java-core/src/main/java/com/jackdb/pgjava/core/StartupOrchestrator.java:137-147`                                                                                     |
| Phase 9  | Simple query                          | Functional but only first result is surfaced. Trailing multi-statement errors are handled per current code.                        | `pg-java-core/src/main/java/com/jackdb/pgjava/core/SimpleQueryResultStream.java:9-13`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:232-243` |
| Phase 10 | Codecs                                | Broad, but not complete. Stable scalar binary exists; numeric/arrays and some complex binary remain text.                          | `docs/plans/overall.md:1112-1135`, `docs/plans/overall.md:1264-1271`                                                                                                     |
| Phase 11 | Extended query                        | Functional. Pipelining remains open.                                                                                               | `docs/plans/overall.md:639-640`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:200-225`                                                         |
| Phase 12 | Prepared statements                   | Useful but not ADR-complete. Cache key omits parameter types and memory budget is entry-count, not bytes.                          | `docs/plans/overall.md:650-662`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:233-235`                                                         |
| Phase 13 | Transactions/savepoints               | Appears implemented; not exhaustively re-tested here.                                                                              | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:455-538`                                                                                          |
| Phase 14 | Cancellation/timeouts                 | Mostly done. Connected-host cancel and pre-send query timeout are present.                                                         | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:390-405`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:1048-1056`       |
| Phase 15 | Error/notice fidelity                 | Improved. SQLSTATE/detail/hint path exists, but JDBC message folding is not fully audited here.                                    | `docs/plans/overall.md:63-65`, `docs/plans/overall.md:809-819`                                                                                                           |
| Phase 16 | Native API polish                     | Adequate for pre-release, not stable. README explicitly says no compatibility guarantee.                                           | `README.md:28-34`                                                                                                                                                        |
| Phase 17 | COPY                                  | Core COPY exists; helpers were open in old phase but compat CopyManager exists. Compat CopyManager IT still deferred in follow-up. | `docs/plans/overall.md:708-710`, `docs/follow-up.md:138-160`                                                                                                             |
| Phase 18 | LISTEN/NOTIFY                         | Implemented with background listener and stop. Need adversarial concurrency coverage.                                              | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:893-974`, `docs/follow-up.md:90-100`                                                              |
| Phase 19 | Large objects                         | Plan stale. Code and ITs exist, including 64-bit seek/tell.                                                                        | `docs/plans/overall.md:730-732`, `pg-java-core/src/test/java/com/jackdb/pgjava/core/it/LargeObjectsIT.java:54-78`                                                        |
| Phase 20 | Multi-host/load balancing             | Code likely exists; plan says no integration coverage.                                                                             | `docs/plans/overall.md:736-745`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnections.java:19-26`                                                            |
| Phase 21 | Pooler compatibility                  | Useful mode exists. Remaining PgBouncer-JDBC and richer policing are open.                                                         | `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:410-414`, `docs/follow-up.md:44-52`                                                           |
| Phase 22 | Logging/observability hooks           | Basic logging only; side modules and event SPI polish are open.                                                                    | `docs/plans/overall.md:755-763`, `docs/plans/overall.md:1292-1293`                                                                                                       |
| Phase 23 | JDBC                                  | Functional first cut, not complete. Multiple result sets, metadata gaps, compat gaps, and confirmed JDBC semantic bugs remain.     | `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:20-27`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:305-320`                 |
| Phase 24 | Hardening/release                     | Mostly open. Some pieces landed but the phase table is stale. No release engineering.                                              | `docs/plans/overall.md:857-869`, `docs/plans/overall.md:948-972`                                                                                                         |

## MVP cut-line delta

The MVP scope says TLS/auth, simple and extended query, pull streams, scalar codecs, transactions, cancellation/timeouts, prepared cache, JDBC basics, batching, and protocol 3.0 are in scope. Evidence: `docs/plans/overall.md:391-403`.

Actual MVP delta:

| MVP item                  | Actual status                                                                                                | Evidence                                                                                                                                                                   |
| ------------------------- | ------------------------------------------------------------------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| TLS plus auth             | Functional, but default security posture is weak unless configured.                                          | `docs/plans/overall.md:271-279`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:247-251`                                                       |
| Simple and extended query | Functional. Simple query only surfaces first result.                                                         | `pg-java-core/src/main/java/com/jackdb/pgjava/core/SimpleQueryResultStream.java:9-13`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:200-225`     |
| Pull stream               | Coherent and well represented in code.                                                                       | `docs/plans/overall.md:164-194`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:50-103`                                                          |
| Codecs                    | Broad, but still gaps relative to pgjdbc parity and binary performance.                                      | `docs/plans/overall.md:1264-1271`                                                                                                                                          |
| Transactions/savepoints   | Implemented at core/JDBC level, not fully re-run here.                                                       | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:455-538`                                                                                            |
| Cancellation/timeouts     | Implemented, but timeout state restoration has a confirmed JDBC bug.                                         | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:690-703`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgConnection.java:542-548`             |
| Prepared cache            | Implemented, but cache key and retry semantics are incomplete.                                               | `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:227-253`, `docs/follow-up.md:102-115`                                                               |
| JDBC basics               | Functional but incomplete. Multiple results are not supported. Several methods return shaped-empty metadata. | `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:305-320`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:1268-1290`        |
| Batching                  | Implemented and tested for ordinary batches; array rewrite exists but has a failure-clearing bug.            | `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:642-688`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:717-724` |
| Protocol 3.0 default      | Appears aligned with ADR. Full 3.2 path not deeply audited here.                                             | `docs/plans/overall.md:137-151`                                                                                                                                            |

## N1 through N7 reconciliation

| Milestone | Plan status                                | Actual verdict                                                                                                                                                | Evidence                                                                                                                 |
| --------- | ------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------ |
| N1        | Mostly done, CI open                       | Mostly accurate. CI workflow exists; hosted validation and local run were not verified here.                                                                  | `docs/plans/overall.md:935-972`, `.github/workflows/ci.yml:32-64`                                                        |
| N2        | Mostly done with explicit security caveats | Accurate in spirit. Default TLS gate remains deliberately deferred.                                                                                           | `docs/plans/overall.md:1005-1093`, `docs/follow-up.md:117-136`                                                           |
| N3        | Mostly done with remaining JDBC items      | Partly stale. CallableStatement ITs exist, but multiple results and generated-key column-index remain open.                                                   | `docs/plans/overall.md:1143-1157`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/CallableStatementIT.java`       |
| N4        | In progress                                | Accurate: compat is useful but not drop-in. Unsupported PGConnection methods remain.                                                                          | `docs/plans/overall.md:1205-1240`, `pg-java-pgjdbc-compat/src/main/java/org/postgresql/PgConnectionImpl.java:143-176`    |
| N5        | Mostly open                                | Plan stale. N5.3 array batch rewrite landed; N5.4 landed; N5.7 partly landed. JMH/pgjdbc comparison/pipelining/differential testing still absent.             | `docs/plans/overall.md:1249-1282`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/BatchArrayRewriteIT.java:18-23` |
| N6        | Open                                       | Accurate. Observability, resilience, native ergonomics, pipelining ergonomics, multi-host polish, JSON side module, and SPI consolidation remain future work. | `docs/plans/overall.md:1292-1312`                                                                                        |
| N7        | Open                                       | Accurate. Release engineering, docs, API lock, and Maven Central publishing are not done.                                                                     | `docs/plans/overall.md:1314-1323`, `README.md:28-34`                                                                     |

# 4. Findings

## F1. High, CONFIRMED: rewritten array batch failures do not clear the batch

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:642-646`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:677-680`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:717-724`

Defect: `executeLargeBatch()` returns immediately from `tryArrayBatch()` when rewrite succeeds, but `executeArrayBatch()` clears `parameterBatch` only after successful execution. If the rewritten statement fails, the batch survives the execute attempt.

Relevant code:

```java
Optional<long[]> rewritten = tryArrayBatch();
if (rewritten.isPresent()) {
    return rewritten.get();
}
```

and:

```java
try {
    PgResultStream stream = core.execute(nativeRewritten, plan.arrayParameters());
    stream.close();
} catch (RuntimeException e) {
    SQLException wrapped = PgSqlExceptions.wrap(e);
    throw PgStatement.batchFailure(wrapped.getMessage(), wrapped.getSQLState(), new long[0], wrapped);
}
parameterBatch.clear();
```

Failure scenario: enable `rewriteBatchUsingArrays=on`, prepare `INSERT INTO t(id) VALUES (?)`, add duplicate ids that violate a primary key, call `executeBatch()`, catch `BatchUpdateException`, then call `executeBatch()` again. The normal per-row batch path clears in a `finally`; the rewritten path does not, so the failed batch is retried.

Fix direction: wrap the array rewrite execution in `try/finally` and clear `parameterBatch` on every execute attempt. Add an IT parallel to `JdbcBatchIT.preparedBatchClearsParametersBatchOnFailure`, but with `rewriteBatchUsingArrays=on` and a batch shape that actually rewrites.

## F2. High, CONFIRMED: generated-key RETURNING rewrite still appends inside trailing comments

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:235-263`, `docs/plans/overall.md:827-829`

Defect: `appendReturning()` trims whitespace and a trailing semicolon, but it does not locate the lexical end of the first SQL statement. A trailing line comment or block comment can swallow or misplace the appended `RETURNING`.

Relevant code:

```java
int end = sql.length();
while (end > 0 && Character.isWhitespace(sql.charAt(end - 1))) {
    end--;
}
if (end > 0 && sql.charAt(end - 1) == ';') {
    end--;
}
return sql.substring(0, end) + " RETURNING " + keyColumnList(keyColumns) + sql.substring(end);
```

Failure scenario: `executeUpdate("insert into t(a) values (1) -- comment", RETURN_GENERATED_KEYS)` rewrites to `insert into t(a) values (1) -- comment RETURNING *`. PostgreSQL treats `RETURNING *` as part of the comment, so the driver reports an update but generated keys are empty.

Fix direction: extend the SQL lexer with an end-of-first-statement locator that skips string literals, quoted identifiers, dollar strings, line comments, and block comments. Insert `RETURNING` before trailing comments and before a real semicolon.

## F3. Medium, CONFIRMED: `setObject(..., Types.BOOLEAN)` silently maps invalid strings to false

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:339-390`

Defect: boolean coercion accepts recognized true-ish values and returns false for everything else. Invalid strings are not rejected.

Relevant code:

```java
String s = x.toString().trim();
return s.equalsIgnoreCase("t")
        || s.equalsIgnoreCase("true")
        || s.equals("1")
        || s.equalsIgnoreCase("y")
        || s.equalsIgnoreCase("yes");
```

Failure scenario: `ps.setObject(1, "not-a-bool", Types.BOOLEAN)` binds `false`. PostgreSQL would reject invalid boolean text if allowed to parse it. The driver silently changes the user's value.

Fix direction: accept both true and false token sets explicitly: true/t/1/y/yes/on and false/f/0/n/no/off. Throw `SQLException` for anything else. Add unit and real-server tests for invalid strings.

## F4. Medium, CONFIRMED: several length-taking stream APIs ignore the supplied length

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:412-415`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:452-455`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:569-572`

Defect: `setUnicodeStream(int, InputStream, int)`, `setNCharacterStream(int, Reader, long)`, and `setNClob(int, Reader, long)` ignore their declared length and read the entire stream/reader.

Relevant code:

```java
public void setUnicodeStream(int parameterIndex, InputStream x, int length) throws SQLException {
    bind(parameterIndex, x == null ? null : new String(readAll(x), StandardCharsets.UTF_8));
}
```

and:

```java
public void setNCharacterStream(int parameterIndex, Reader value, long length) throws SQLException {
    setCharacterStream(parameterIndex, value);
}
```

Failure scenario: caller passes a reader containing `abcdef` with length 3. JDBC expectation is that only `abc` is bound; this driver binds `abcdef`.

Fix direction: route all length-taking overloads through `readN(...)` with length validation. Add tests for exact length, shorter-than-declared stream, and longer-than-declared stream.

## F5. Medium, CONFIRMED: `readN(InputStream,long)` does not enforce exact declared length

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:484-491`

Defect: the comment says "Reads exactly (up to) length", but `InputStream.readNBytes(n)` returns fewer bytes on EOF without throwing. The code accepts short streams silently.

Relevant code:

```java
int n = checkedLength(length);
try {
    return in.readNBytes(n);
}
```

Failure scenario: caller calls `setBinaryStream(1, stream, 10)` where the stream has 3 bytes. The driver binds 3 bytes instead of failing or otherwise making the truncation explicit.

Fix direction: after `readNBytes(n)`, check `bytes.length == n`; if not, throw `SQLException`. Do the same for reader length paths.

## F6. Medium, CONFIRMED: JDBC `isValid(timeout)` and NOTIFY listener can clear `setNetworkTimeout`

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgConnection.java:542-548`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgConnection.java:356-367`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:690-703`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:893-974`

Defect: JDBC `setNetworkTimeout` stores a timeout and applies it to the core transport. `CoreConnection.isValid(Duration)` temporarily sets a read timeout but restores `config.socketTimeout()`, not the current JDBC network timeout. The NOTIFY listener finally block also restores `config.socketTimeout()`.

Relevant code:

```java
this.networkTimeout = Duration.ofMillis(milliseconds);
core.setNetworkTimeout(this.networkTimeout);
```

and:

```java
channel.transport().setReadTimeout(timeout);
try {
    return isValid();
} finally {
    channel.transport().setReadTimeout(config.socketTimeout());
}
```

Failure scenario: application calls `conn.setNetworkTimeout(executor, 500)`, then `conn.isValid(5)`. After `isValid`, `conn.getNetworkTimeout()` still returns 500, but the transport read timeout has been reset to the original configured socket timeout. Subsequent queries no longer honor the JDBC network timeout.

Fix direction: core should maintain an effective read-timeout override stack or expose get/set of the current transport timeout. `isValid` and listener poll should restore the previous effective value, not the immutable config default.

## F7. Medium, CONFIRMED: ADR-0008's per-value pre-read limit is not implemented

Location: `docs/plans/overall.md:240-246`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:181-205`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/SizeLimits.java:57-61`

Defect: the ADR says message and per-field/DataRow length are checked before any buffer grows. The actual code checks whole-message length before buffering, but checks per-value length only after a complete DataRow frame has already been buffered and decoded.

Relevant code:

```java
Values are zero-copy slices of an already-buffered frame
(allocation is bounded by maxMessageLength), so this is
a fail-fast policy check rather than an allocation guard
```

Failure scenario: application sets `maxSingleValueLength=1MB` but leaves `maxMessageLength` at the 1 GiB default. A malicious server sends a DataRow with one 200 MB field. The driver buffers the 200 MB frame, decodes offsets, then rejects. That is not the promised pre-read allocation guard.

Fix direction: either correct ADR/docs to say per-value cap is post-frame policy only, or move DataRow value-length enforcement into protocol decoding before skipping each field body. The latter requires the protocol decoder to know per-value limits or a callback policy.

## F8. Medium, CONFIRMED: strict layering is violated by JDBC depending directly on protocol

Location: `docs/plans/overall.md:40-43`, `AGENTS.md:74-77`, `pg-java-jdbc/src/main/java/module-info.java:8-11`

Defect: the plan and AGENTS file require `pg-java-jdbc -> pg-java-core -> pg-java-protocol`, but JDBC directly requires protocol.

Relevant code:

```java
requires transitive com.jackdb.pgjava.core;
requires com.jackdb.pgjava.protocol;
```

Failure scenario: protocol OID/status details become part of JDBC's compile-time implementation surface. Future protocol changes must account for JDBC imports directly, making the core abstraction leaky.

Fix direction: move OID/type/status abstractions that JDBC needs into core, or expose core-level stable wrappers. Then remove `requires com.jackdb.pgjava.protocol` from JDBC.

## F9. Medium, PLAUSIBLE: prepared-statement cache key omits parameter types despite ADR-0012

Location: `docs/adr/ADR-0012-prepared-statement-and-query-mode-policy.md:20-25`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:233-235`

Defect: ADR-0012 says the cache is keyed by SQL, parameter types, and search_path. Code keys only by SQL and search_path.

Relevant code:

```java
String key = sql + '\0' + runtimeParameters.getOrDefault("search_path", "");
```

Failure scenario: the risk is highest for ambiguous SQL whose parameter types are inferred differently by context or where callers expect different `stringType`/typed-null behavior across executions. I did not reproduce a concrete server failure here. The code prepares named statements with `new int[0]` type hints, so PostgreSQL's own inference may mask many cases.

Fix direction: either update ADR-0012 to remove parameter types from the key, or include described parameter OIDs/type policy in the key where it matters. Add regression tests using ambiguous/null/string parameters and repeated executions over the same SQL text.

## F10. Medium, CONFIRMED: multiple result sets are still not implemented

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:20-27`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgStatement.java:305-320`, `docs/follow-up.md:13-22`

Defect: a multi-statement simple query exposes only the first result. `getMoreResults` always returns false.

Relevant code:

```java
return false; // only one result is exposed in the first cut
```

Failure scenario: `Statement.execute("select 1; select 2")` exposes only the first result. `getMoreResults()` closes/drains and returns false, losing the second result.

Fix direction: introduce a core `nextResult()` contract that keeps the connection busy until ReadyForQuery and lets JDBC advance through results.

## F11. Low to Medium, CONFIRMED: pgjdbc compat surface is not drop-in

Location: `pg-java-pgjdbc-compat/src/main/java/org/postgresql/PgConnectionImpl.java:143-176`, `docs/plans/overall.md:1205-1240`

Defect: several pgjdbc `PGConnection` methods still throw `UnsupportedOperationException` or `SQLFeatureNotSupportedException`.

Failure scenario: application code that does `conn.unwrap(PGConnection.class).setPrepareThreshold(0)` or `addDataType(...)` works on pgjdbc but throws here.

Fix direction: classify each method as must-have for drop-in parity, intentional non-goal, or migration-only stub. Implement the high-frequency ones (`setPrepareThreshold`, `getPrepareThreshold`, default fetch size, cancelQuery, escapeLiteral/escapeIdentifier) before claiming drop-in compatibility.

## F12. Low, CONFIRMED: DatabaseMetaData Javadoc is stale and secondary methods are shaped-empty

Location: `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:13-18`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:1268-1290`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:1315-1335`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:1338-1367`

Defect: the class Javadoc says catalog query methods are empty and deferred; the implementation now has some real catalog queries, but many secondary methods still return empty result sets.

Failure scenario: metadata consumers asking for procedure columns, function columns, privileges, best row identifiers, or attributes get an empty shaped result even when objects exist.

Fix direction: update the Javadoc to reflect partial implementation. Fill or explicitly document remaining empty methods in the conformance matrix.

# 5. ADR assumption validation

| ADR      | Assumption                                                                             | Verdict                      | Evidence                                                                                                                                                                                                                                                                                 |
| -------- | -------------------------------------------------------------------------------------- | ---------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| ADR-0001 | Blocking orchestration, virtual-thread friendly, no `synchronized` across blocking I/O | HOLDS                        | Socket/TLS writes use `ReentrantLock`; no production `synchronized` hit was found in owned I/O. Evidence: `AGENTS.md:20-22`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/transport/SocketTransport.java:23-34`                                                                    |
| ADR-0002 | Strict module direction and minimal deps                                               | AT RISK                      | Protocol zero-dep holds and core deps are limited, but JDBC directly requires protocol. Evidence: `pg-java-protocol/pom.xml:18-24`, `pg-java-core/pom.xml:18-34`, `pg-java-jdbc/src/main/java/module-info.java:8-11`                                                                     |
| ADR-0003 | Unit tests, mock server, golden fixtures, IT matrix, fuzz, nonpinning                  | AT RISK                      | Many tests exist, but plan admits some fixtures are spec-derived and not ground truth; I could not run tests here. Evidence: `docs/plans/overall.md:478-493`, `pom.xml:294-331`                                                                                                          |
| ADR-0004 | Supported maintained servers, protocol 3.0 default, capability gating                  | HOLDS with unverified matrix | CI matrix covers 14-18; git history suggests more, but local run not possible. Evidence: `.github/workflows/ci.yml:47-64`, `docs/plans/overall.md:135-151`                                                                                                                               |
| ADR-0005 | Pull-first streaming, transient rows, busy connection, close drains                    | HOLDS                        | PullResultStream advances row by row and releases on completion; simple query drains later results. Evidence: `docs/plans/overall.md:164-194`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:50-103`                                                          |
| ADR-0006 | Deliberate native API before JDBC hardens                                              | AT RISK                      | Native API exists, but APIs are still evolving and no compatibility guarantees exist. Evidence: `README.md:28-34`                                                                                                                                                                        |
| ADR-0007 | Unchecked typed core exceptions, JDBC maps to SQLException                             | HOLDS                        | Plan and JDBC wrapper path align; not exhaustively tested here. Evidence: `docs/plans/overall.md:209-233`, `docs/plans/overall.md:809-819`                                                                                                                                               |
| ADR-0008 | Heap buffers, bounded growth, optional pre-read size limits                            | VIOLATED in part             | Message cap is pre-read; per-value cap is post-frame. Evidence: `docs/plans/overall.md:240-246`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:181-205`                                                                                                       |
| ADR-0009 | Full TLS spectrum, channel binding, downgrade protection, safe posture                 | AT RISK                      | Mechanisms exist, but default is prefer with plaintext fallback and no validation in encrypt-only modes. Evidence: `docs/plans/overall.md:252-279`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:247-251`                                                  |
| ADR-0010 | Clearable secrets at driver boundary, never logged                                     | HOLDS mostly                 | Auth code zeroes cleartext and MD5 buffers; warnings do not include secrets. Evidence: `pg-java-core/src/main/java/com/jackdb/pgjava/core/auth/StandardAuthenticator.java:91-117`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/auth/StandardAuthenticator.java:136-147`           |
| ADR-0011 | Safe session defaults, conservative binary policy, type cache invalidation             | HOLDS mostly                 | Binary policy is conservative and session bootstrap is present; complex type coverage still incomplete. Evidence: `docs/plans/overall.md:292-315`, `docs/plans/overall.md:1264-1271`                                                                                                     |
| ADR-0012 | Query mode, prepareThreshold, cache keyed by SQL + parameter types + search_path       | AT RISK                      | Query mode and threshold exist; key omits parameter types; known retry residuals remain. Evidence: `pg-java-core/src/main/java/com/jackdb/pgjava/core/QueryMode.java:5-22`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:233-253`, `docs/follow-up.md:102-115` |
| ADR-0013 | Pooler-compatible mode and docs                                                        | HOLDS with gaps              | Mode exists, but PgBouncer-JDBC expansion remains open. Evidence: `pg-java-core/src/main/java/com/jackdb/pgjava/core/PgConnectionConfig.java:410-414`, `docs/follow-up.md:44-52`                                                                                                         |
| ADR-0014 | Opt-in array batch rewrite, no values in SQL text, safe INSERT first                   | HOLDS with bug               | SPI and rewrite exist, but rewritten failure path does not clear the batch. Evidence: `docs/adr/ADR-0014-batch-array-rewrite.md:49-70`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:697-724`                                                             |

# 6. What is left to do

## A. To reach the stated MVP cut line

1. Fix confirmed JDBC semantic bugs before adding features.

   * Clear array-rewrite batches in `finally`.
   * Fix generated-key RETURNING insertion around trailing comments.
   * Reject invalid boolean coercions.
   * Honor length-taking stream overloads.
   * Enforce exact declared stream lengths.
   * Preserve network timeout state across `isValid` and NOTIFY listener poll mode.

2. Make the plan truthful.

   * Flip stale checkboxes and remove stale coverage-gap notes.
   * Separate "implemented", "unit-tested", "integration-tested", and "CI-verified".
   * Mark default security posture as opportunistic, not secure by default.

3. Restore strict module layering.

   * Move OID/status abstractions up into core.
   * Remove `requires com.jackdb.pgjava.protocol` from JDBC.

4. Decide the ADR-0008 truth.

   * Either implement pre-read per-value caps inside DataRow decode, or explicitly downgrade the claim to post-frame policy enforcement.

5. Finish the MVP JDBC contract gaps that affect normal tools.

   * Multiple results or documented non-support.
   * Generated keys by column index.
   * Basic `DatabaseMetaData` real-server ITs.
   * `PGSimpleDataSource` real connection IT.
   * PgBouncer-JDBC smoke.

6. Make the build runnable by reviewers.

   * Add `mvnw`, or state Maven as an external hard requirement and ensure CI is the source of truth.
   * Keep local `scripts/run-integration-matrix.sh`, but do not use it as evidence unless logs are checked in or CI is green.

## B. To reach pgjdbc drop-in parity, N4

1. Define compat scope in writing before implementing more.

   * Migration aid vs true drop-in are different products.
   * Current code is not true drop-in because PGConnection methods still throw.

2. Implement high-frequency pgjdbc extension methods.

   * `setPrepareThreshold`, `getPrepareThreshold`, default fetch size, `cancelQuery`, `escapeLiteral`, `escapeIdentifier`, `addDataType`.
   * Add pgjdbc behavior tests for each.

3. Add compat real-server ITs.

   * CopyManager round trip.
   * PGConnection PID and notifications.
   * PGSimpleDataSource getConnection.
   * Automatic `getObject` to `PGobject` for unknown/custom types.

4. Expand JDBC conformance from "matrix classified" to "behavior pinned".

   * Server-executing assertions for metadata, generated keys, callable statements, scrollable/updatable result sets, arrays, network timeout, holdability, savepoints, and SQL warnings.

5. Match pgjdbc failure semantics where applications depend on them.

   * Batch counts and chained exceptions.
   * SQLState subclass mapping.
   * URL/property aliases and ignored-property behavior.
   * `ssl=true` and `sslmode` compatibility decisions documented with tests.

## C. To reach the "best driver" bar, N5 through N7

1. Build the JMH harness and compare to pgjdbc directly.

   * Connect latency, one-row query, 100-500 row query, large result decode, prepared repeat, batch insert, COPY, fetchSize, TLS, virtual-thread concurrency.
   * Without this, "faster than pgjdbc" is not an engineering claim.

2. Add differential testing.

   * Same queries against pgjdbc and pg-java.
   * Compare values, types, metadata, nulls, exceptions, warnings, and transaction status.
   * Start with scalar/temporal/array/json/range edge cases.

3. Finish binary fast paths deliberately.

   * Numeric and array binary need benchmarks and correctness tests.
   * Unnamed one-shot binary should be policy-gated because it costs an extra round trip.
   * Keep text fallback for user-defined/complex types unless proven stable.

4. Add pipelining only after batch correctness is solid.

   * Preserve `BatchUpdateException` semantics.
   * Bound in-flight windows.
   * Define error-boundary recovery before optimizing.

5. Continue hot-path allocation work.

   * COPY-IN coalescing.
   * Prepared cache key memoization.
   * CommandComplete parsed tag memoization.
   * Direct binary numeric getters where safe.

6. Add observability and resilience as side modules, not core deps.

   * OpenTelemetry and Micrometer wrappers.
   * Protocol violation/failure-injection suite.
   * Resource-exhaustion tests.

7. Release engineering.

   * Reproducible builds.
   * API freeze and Revapi/japicmp after freeze.
   * Full Javadocs and user guide.
   * Signed Maven Central artifacts.
   * Semver and changelog.

# 7. Recommended plan edits

* Change the guiding principle "Security by default" to "Secure modes are first-class; default remains libpq-compatible opportunistic TLS unless changed." Evidence: `docs/plans/overall.md:66-67`, `docs/plans/overall.md:271-279`.
* Under ADR-0008, replace "per-field/DataRow length checked before any buffer grows" with the current truth, or add an open item to implement true pre-read value caps. Evidence: `docs/plans/overall.md:240-246`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/PullResultStream.java:181-205`.
* Under ADR-0012, either remove "parameter types" from the cache-key claim or add an open correctness item to include parameter types. Evidence: `docs/adr/ADR-0012-prepared-statement-and-query-mode-policy.md:20-25`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:233-235`.
* Mark N4.4 as a release blocker for architecture, not a cleanup nicety. The JDBC module currently requires protocol. Evidence: `docs/plans/overall.md:1227-1229`, `pg-java-jdbc/src/main/java/module-info.java:8-11`.
* Update C19.1: large-object automated coverage exists. Evidence: `docs/plans/overall.md:730-732`, `pg-java-core/src/test/java/com/jackdb/pgjava/core/it/LargeObjectsIT.java:17-21`.
* Update C23.13: ordinary JDBC batch automated coverage exists. Keep a separate open item for array-rewrite failure semantics. Evidence: `docs/plans/overall.md:832-836`, `pg-java-jdbc/src/test/java/com/jackdb/pgjava/jdbc/it/JdbcBatchIT.java:16-19`.
* Update N5.3 from open to "implemented with known correctness bug." Evidence: `docs/plans/overall.md:1255-1255`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgPreparedStatement.java:697-724`.
* Update N5.7 to remove already-landed items: cached CodecContext and reused outbound encoder. Evidence: `docs/plans/overall.md:1273-1282`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java:1088-1097`, `pg-java-core/src/main/java/com/jackdb/pgjava/core/WireChannel.java:22-40`.
* Update C24.2 and C24.4 to reflect N1.7/N1.9 progress, or split them into "implemented locally" and "verified in CI." Evidence: `docs/plans/overall.md:862-864`, `docs/plans/overall.md:948-972`, `pom.xml:259-288`.
* Add explicit checklist items for the confirmed bugs in this report:

  * Array-rewrite batch clearing on failure.
  * RETURNING insertion before trailing comments.
  * Strict boolean coercion.
  * Length-taking stream overloads.
  * Exact stream length enforcement.
  * Network timeout restoration.
* Update `PgDatabaseMetaData` Javadoc or the plan's N3.3 status so they agree. Evidence: `docs/plans/overall.md:1136-1142`, `pg-java-jdbc/src/main/java/com/jackdb/pgjava/jdbc/PgDatabaseMetaData.java:13-18`.

# 8. Open questions

* I could not execute the unit test suite, build gates, or integration tests because this environment lacks Maven and Docker. A real due-diligence signoff still needs green `mvn -q clean install`, green `mvn -q test`, and green `mvn -q verify -Pintegration-tests` across the configured PostgreSQL matrix.
* I did not exhaustively read every Java method in all 453 Java files. I inspected every module, the plan, ADR summaries, build files, signal sweeps, major protocol/core/JDBC/compat paths, and representative ITs. Areas not deeply audited: every JDBC getter/setter combination, every DatabaseMetaData query, every codec edge case, every TLS material-loading branch, and every pgjdbc property mapping.
* I could not verify hosted GitHub Actions status from the tarball. The workflow exists, but "green on hosted CI" remains outside local evidence.
* I did not reproduce F1 through F6 with a live PostgreSQL server because tests could not run here. They are marked CONFIRMED because they follow directly from the cited code paths and concrete API scenarios, not because I observed live failures.
* I did not validate the full PostgreSQL 9.1 through 18 integration matrix implied by recent history. The current ADR floor remains 14 through 18, while the git log indicates work beyond that floor. The plan should explicitly decide whether older servers are now supported or merely opportunistically tested.
