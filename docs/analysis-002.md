## Scope

I reviewed the uploaded `pg-java.tgz` archive as a source tree. I inspected the module layout, Maven configuration, docs, roadmap, protocol layer, core connection layer, JDBC layer, pgjdbc-compat layer, security-sensitive paths, tests, and build hygiene.

I could not run the full Maven reactor because `mvn` is not installed in the sandbox. I did compile the dependency-free protocol module with `javac` and then compiled all main sources with local stubs for external dependencies. Main source compilation succeeded under Java 21. That is useful, but it is not a substitute for `mvn verify`, integration tests, JDBC conformance tests, or PostgreSQL matrix testing.

# Overall verdict

This is a serious pre-release driver, not a toy. The architecture is substantially better than most early driver projects: clean protocol/core/JDBC separation, a real sans-I/O protocol layer, virtual-thread-friendly blocking design, native PostgreSQL concepts exposed below JDBC, broad integration-test intent, and a security model that has clearly been thought through.

It is not yet close to being “the best PostgreSQL JDBC driver” in production terms. The pure PostgreSQL core is much stronger than the JDBC compatibility surface. The main risks are not lack of ambition or bad architecture. The risks are contract completeness, security-by-default choices, JDBC edge cases, pgjdbc compatibility gaps, and insufficient automated verification.

## Rating

| Area                     |   Rating | Notes                                                                                                                                            |
| ------------------------ | -------: | ------------------------------------------------------------------------------------------------------------------------------------------------ |
| Architecture             | 8.5 / 10 | Strong module model, mostly clean layering, good native-core-first design.                                                                       |
| Protocol layer           |   8 / 10 | Compact, testable, defensive, dependency-free. Needs stricter validation and value semantics polish.                                             |
| Native PostgreSQL core   | 7.5 / 10 | Broad feature work: auth, TLS, COPY, transactions, notifications, cursors, type system, multi-host. Needs stronger failure semantics and limits. |
| Security design          | 7.5 / 10 | Good primitives: SCRAM, channel binding, `require_auth`, redaction, secret handling. Defaults and memory hygiene need work.                      |
| Security default posture |   6 / 10 | `sslmode=PREFER` and unlimited frame size are not appropriate defaults for a “most secure” driver.                                               |
| JDBC implementation      | 5.5 / 10 | Large surface exists, but too many JDBC contract details are incomplete or no-op.                                                                |
| pgjdbc compatibility     | 4.5 / 10 | Useful start, but not remotely drop-in yet. Exception mapping and vendor extensions are major gaps.                                              |
| Testing strategy         | 7.5 / 10 | Many good tests exist. CI, matrix coverage, conformance, fuzzing gates, and benchmarks are missing or not proven.                                |
| Production readiness     |   5 / 10 | Promising, but not ready as a general replacement driver.                                                                                        |
| Project potential        |   9 / 10 | The foundation is strong enough to become excellent.                                                                                             |

My practical rating: **7 / 10 as an ambitious pre-release driver**, **5 / 10 as a production JDBC replacement**, and **8+ / 10 potential if the next phase focuses on correctness and verification rather than adding features.**

# 1. What is good

## The architecture is fundamentally sound

The module split is the right one:

```text
pg-java-protocol
pg-java-core
pg-java-jdbc
pg-java-pgjdbc-compat
pg-java-coverage
```

The protocol module is dependency-free and compiled independently with `javac`. That is a major strength. It means the PostgreSQL wire protocol can be tested, fuzzed, reasoned about, and eventually reused without dragging in JDBC or transport policy.

The core layer appears to own native PostgreSQL behavior: startup, auth, TLS negotiation, simple/extended query execution, transactions, cursors, COPY, notifications, prepared statement caching, and type codecs.

The JDBC layer sits mostly above that, which is the correct direction. JDBC should not be the foundation of the driver. PostgreSQL is the foundation, JDBC is one API surface over it.

There is one layering violation: `pg-java-jdbc` directly imports protocol types such as `protocol.Oids` and `TransactionStatus`. This is not catastrophic, but it breaks the intended strict layering. OIDs and transaction state should be exposed through core-level abstractions, not pulled directly from protocol into JDBC.

## The project is much more complete than the README says

The README is stale and says the project has no usable driver code. That is no longer true.

The archive contains roughly:

```text
~20k lines of main Java source
~15k lines of tests
5 Maven modules
hundreds of Java files
protocol, core, JDBC, pgjdbc-compat, and coverage modules
```

That is substantial implementation work.

The stale README is a problem, but the codebase itself is not just scaffolding.

## The protocol layer is clean and testable

The protocol layer has several good properties:

* Dependency-free.
* Clear message model.
* Separate encoder/decoder/buffer logic.
* Defensive frame length handling when limits are configured.
* Bounds checking in read buffers.
* Fuzz-style tests and golden wire fixtures.
* No JDBC leakage.
* No transport dependency.
* Good fit for sans-I/O testing.

This is one of the strongest parts of the project.

## The blocking / virtual-thread design is coherent

The main code avoids project-owned `synchronized` usage. That is the right direction for a Java 21 driver intended to work well with virtual threads.

The choice to build a clean blocking driver first is also correct. For PostgreSQL drivers, async-first often contaminates the entire architecture. A blocking protocol/core with good cancellation and well-defined ownership can be faster, simpler, and easier to reason about.

There will still be JDK-level pinning concerns around sockets, SSL, and blocking streams, but the project-level discipline is good.

## The native core has real PostgreSQL coverage

The core is not just `SELECT 1`.

It includes substantial work around:

* Startup and authentication.
* Trust, cleartext, MD5, SCRAM, and SCRAM-PLUS.
* TLS and direct TLS.
* Channel binding policy.
* `require_auth`.
* Multi-host connection attempts.
* Target-server-type style behavior.
* Simple and extended query modes.
* Pull-based result streaming.
* Prepared statement cache.
* Transactions, savepoints, autosave-like behavior.
* Cursors.
* COPY.
* LISTEN / NOTIFY.
* Large objects.
* Type codecs.
* Arrays, ranges, multiranges, and user-defined type registration.

That is a serious base.

## Security has clearly been considered

There are good security decisions in place:

* SCRAM is delegated to a dedicated SCRAM implementation rather than hand-rolled.
* SCRAM server-final verification is present.
* Channel binding policy distinguishes `disable`, `prefer`, and `require`.
* `require` mode rejects downgrade cases where channel binding should have been used.
* `require_auth` exists and can be used to reject unexpected authentication modes.
* Passwords are represented as `char[]` through a `Secret` abstraction.
* `toString()` redacts secrets.
* Config stringification appears to avoid leaking passwords.
* Cleartext and MD5 auth byte arrays are at least partly zeroed after use.
* TLS `verify-full` uses JSSE endpoint identification.
* SNI is avoided for literal addresses.
* Direct TLS advertises ALPN `postgresql`.

This is better than a typical early-stage driver.

## The SQL parser is not merely regex-based

The JDBC SQL rewrite layer appears to handle real lexical structure:

* Single-quoted strings.
* Double-quoted identifiers.
* Line comments.
* Block comments.
* Nested block comments.
* Dollar-quoted strings.
* `?` to `$n` rewriting.
* Basic JDBC escape processing.
* `??` literal handling.

That is important. Placeholder rewriting is a common source of correctness and security bugs in JDBC drivers. This implementation is directionally right.

## The test suite has good intent

The tests cover far more than unit-level happy paths.

There are protocol tests, fuzz decode tests, wire corpus tests, core tests, and integration-style tests for PostgreSQL behavior including TLS, PgBouncer, auth, COPY, cursors, cancellation, notifications, transactions, and type behavior.

This is the right testing shape. The missing piece is proving that this all runs continuously across versions and configurations.

## The build has some strong governance choices

The Maven setup includes useful foundations:

* Java 21 release targeting.
* Enforcer rules.
* Dependency convergence.
* Duplicate dependency checks.
* Reactor convergence.
* Spotless formatting.
* JaCoCo configuration.
* Failsafe integration-test profile.
* Testcontainers BOM.
* Minimal runtime dependency set.

That is good. It is still not enough for this kind of driver, but the direction is correct.

# 2. What is bad

## The documentation is stale and internally inconsistent

This is the most obvious project hygiene issue.

Examples:

* `README.md` says the project is early scaffolding with no usable driver code. That is false now.
* `PgConnectionConfig` comments still describe multi-host support as a future phase, while multi-host connection code exists.
* `docs/analysis.md` contains findings that appear stale. For example, it claims `QueryMode.SIMPLE` is not honored and that the prepared statement cache has unbounded promotion counters. The current code appears to have addressed those.
* Roadmap checkboxes are stale. Several items appear implemented but remain unchecked.
* pgjdbc compatibility documentation claims exception factory behavior that does not appear wired.

For a driver project, stale docs are not cosmetic. They cause incorrect usage, incorrect review, and incorrect prioritization.

## There is no visible CI workflow

I found no `.github/workflows` setup in the archive.

That is a major gap. A database driver needs continuous verification across:

* Java versions.
* PostgreSQL versions.
* TLS modes.
* SCRAM modes.
* PgBouncer modes.
* Unix socket / TCP.
* simple / extended query paths.
* JDBC compatibility behavior.
* fuzz and corpus tests.
* integration tests.
* conformance tests.
* formatting and static analysis.

Without CI, the existing tests are only intent, not a quality gate.

## A source file contains a literal NUL byte

`pg-java-core/src/main/java/com/jackdb/pgjava/core/CoreConnection.java` contains a literal NUL byte in source text in the prepared statement cache key separator expression.

That should be fixed immediately.

Even if Java accepts it in a char literal context, it is bad source hygiene. It causes tools like `rg` to treat the file as binary and skip normal text behavior. It should be replaced with an escaped form such as `'\0'` or, preferably, a visible delimiter constant.

This also justifies adding a source-control gate rejecting control characters in source files.

## Security defaults are not strong enough for the stated goal

The current default posture appears compatibility-oriented, not “most secure driver” oriented.

The default `sslMode` is `PREFER`. That matches libpq-style compatibility, but it allows fallback to weaker behavior. For a new security-forward driver, that is not the right default unless the project explicitly chooses compatibility over security.

Also, `sslmode=require` style behavior uses an insecure trust manager for encryption-only TLS, again matching PostgreSQL/libpq convention. That must be documented very loudly:

```text
sslmode=require encrypts traffic but does not authenticate the server.
```

For a driver whose stated goal is “most secure,” the preferred default should be closer to:

```text
sslmode=verify-full
channelBinding=require or prefer
require_auth=scram-sha-256-plus,scram-sha-256
bounded message sizes
explicit opt-in for insecure TLS modes
```

You can still support libpq-compatible insecure modes, but they should be explicit.

## Frame size limits default to unlimited

The protocol layer supports size limits, which is good. But the default path appears to allow unlimited frame accumulation.

That means a malicious or broken server can advertise or stream huge/incomplete frames and force memory growth unless the caller configured a cap. This is a denial-of-service risk.

A secure driver should have a sane default maximum message size. Users needing extreme values can opt out.

This should be treated as a release blocker.

## Secret zeroing is incomplete

The project has a `Secret` abstraction and does some byte-array clearing. That is good, but incomplete.

Examples of concern:

* `PgWriteBuffer.reset()` only resets length. It does not zero the previous contents.
* Auth messages are written into buffers, copied to byte arrays, and sent. Not all intermediate buffers are cleared.
* `Secret.toUtf8Bytes()` goes through charset encoding machinery that can leave intermediate byte storage outside explicit control.
* TLS key password paths likely create additional `char[]` copies that should be audited and cleared.

Java cannot guarantee perfect memory hygiene, but the project should still be consistent. If it claims secret handling, it should clear project-owned buffers and avoid unnecessary copies.

## Transport/write failures may not reliably mark the connection broken

Read-side failures appear to mark the core connection broken in several places. Write-side failures are less consistently wrapped.

If `channel.send()` or transport write/flush fails, `CoreConnection.isBroken()` may not always reflect that failure. That matters for pools and application retry logic.

A driver should centralize all I/O and protocol failure paths so that any unrecoverable failure marks the connection broken exactly once.

This is important for correctness, pooling, and security.

## Protocol value objects with arrays have bad default equality

Several protocol records carry `byte[]`, `byte[][]`, or arrays of slices. Java record equality on arrays is identity equality, not deep equality.

This affects public-ish value objects such as password/SASL messages, COPY data, function-call messages, backend key data, authentication payloads, and data rows.

This may not affect runtime behavior, but it is a correctness and testing trap. Tests can accidentally pass by using `assertArrayEquals`, while users or future code get surprising equality semantics.

Either make these objects explicitly identity-based and document that, or override `equals()` / `hashCode()` for deep value semantics.

## Protocol encoder should fail fast on count overflow

PostgreSQL protocol fields often use 16-bit counts. The buffer writer writes low 16 bits. That is fine as a primitive, but higher-level message encoders must validate counts before writing.

For example, Bind parameter format counts, parameter counts, result format counts, and function-call argument counts should reject values above `65535`. Silent truncation would corrupt the wire message.

This should be fixed in the protocol layer, not left to callers.

## Protocol decoder is too lenient for trailing bytes

Some known fixed-format messages appear to decode their expected fields without rejecting trailing payload bytes.

There are cases where forward compatibility argues for leniency, but for known fixed-shape backend messages, rejecting trailing junk is generally safer. It catches server bugs, proxy corruption, desync, and decoder mistakes.

At minimum, this should be an explicit policy with tests.

## Performance architecture is good, but there are avoidable copies

The project has good performance instincts: pull streaming, slices, blocking I/O, minimal deps, no callback-heavy design.

But the current implementation still has major copy points:

* `FrameReader` copies each frame payload into a fresh `byte[]`.
* `DataRow` slices avoid per-column copies, but only inside that copied frame.
* `WireChannel.send()` materializes encoded message batches into a byte array before writing.
* Large parameter values and stream setters may be fully materialized.

This is acceptable for an MVP. It is not yet “fastest driver” territory.

The right order is still correctness first, then benchmark-driven removal of copies.

## JDBC query timeout is not actually enforced per statement

`Statement.setQueryTimeout()` appears to store the timeout value, but it is not fully wired into core execution per statement.

The core has query timeout support through cancellation scheduling. JDBC needs to call into that path consistently for:

* `Statement.execute*`
* `PreparedStatement.execute*`
* batch execution
* callable execution
* generated keys paths

Similarly, `Connection.setNetworkTimeout()` appears to store state but not enforce it through socket/network operations.

These are JDBC contract gaps.

## `maxFieldSize` appears to be stored but not enforced

JDBC `Statement.setMaxFieldSize()` should affect returned column data for applicable types. Storing it without applying it is misleading.

Either implement it correctly or explicitly document unsupported behavior and fail where appropriate. Silent no-op behavior is bad for a JDBC driver.

## `maxRows` behavior can leave the connection busy

The result set stops returning rows once `maxRows` is reached, but remaining rows may only be drained on close.

That means a caller can hit `maxRows`, receive `false`, and still have the connection tied to an unfinished stream until cleanup. JDBC users often expect the statement/connection to become usable after the result is exhausted from their perspective.

This needs a deliberate policy:

* Auto-drain when `maxRows` is hit.
* Or close/cancel the portal.
* Or strictly document and enforce close-before-reuse.

For JDBC compatibility, auto-drain or close-portal behavior is safer.

## Multiple result sets are incomplete

JDBC has explicit support for multiple results from a single execution. The current statement implementation appears to expose only the first result in important paths.

That is not enough for general JDBC compatibility, especially with multi-statement simple queries, stored procedures, and update-count/result-set sequences.

This is a high-priority JDBC correctness item.

## Generated keys are too naive

The generated keys implementation appears to append `RETURNING *` or quoted columns.

That is not robust enough.

Potential problems include:

* SQL ending with semicolon.
* SQL ending with comments.
* Existing `RETURNING` inside a string or comment.
* Complex `WITH` statements.
* `ON CONFLICT` forms.
* Column-index generated keys fallback to `RETURNING *`, which is not equivalent.
* Non-DML statements.

Generated-key rewriting needs proper lexer/parser integration or a narrower supported contract.

## JDBC escape translation has correctness bugs

The JDBC escape parser is a good start, but some translations appear incorrect.

Examples:

* `dayofmonth` translation appears syntactically wrong.
* `locate(substr, str)` cannot be translated to PostgreSQL `position` without argument reordering.
* `locate(substr, str, start)` needs more complex handling.
* `{fn user()}` and `{fn database()}` style mappings need careful syntax validation.
* `{call ...}` is handled as function-style `SELECT * FROM ...`, not full procedure call semantics.
* `{?= call ...}` return-parameter behavior is not complete.
* Unknown escape clauses may be silently rewritten instead of rejected.

This area needs a dedicated compatibility test suite against pgjdbc behavior.

## JDBC parameter typing is incomplete

Important gaps:

* `setNull(index, sqlType)` appears to ignore `sqlType`.
* `setObject(index, value, targetSqlType)` appears to ignore target type and scale details.
* `setArray()` is unsupported or incomplete.
* `Connection.createArrayOf()` is missing or unsupported.
* Stream setters materialize values into memory.
* Blob/Clob paths cast lengths down to `int`, which is unsafe for large values.
* Binary-vs-text parameter format policy is not yet mature.

This is a major JDBC surface-area gap.

## CallableStatement is not JDBC-complete

The `CallableStatement` implementation appears function-oriented, not procedure-complete.

Concerns:

* `{call ...}` maps to `SELECT * FROM function(...)`.
* PostgreSQL procedures using `CALL` are not represented correctly.
* Registered OUT parameters are skipped from input binding, which breaks INOUT cases.
* Named parameters are incomplete.
* Return parameter handling is incomplete.

This should not be advertised as complete CallableStatement support yet.

## ResultSet conversion needs stricter correctness

Several numeric getters appear to use narrowing conversions such as `byteValue()`, `shortValue()`, or `floatValue()`.

For a correctness-focused driver, conversions should detect overflow and throw appropriate SQL exceptions rather than silently truncating.

This matters for JDBC compliance and data integrity.

## pgjdbc compatibility is very incomplete

The compatibility module is useful, but it is not yet a drop-in pgjdbc replacement.

The biggest issue: `org.postgresql.util.PSQLException` compatibility appears not to be wired into the actual exception creation path. Documentation suggests a factory is installed, but the visible implementation does not appear to do that.

That means code like this may not work as expected:

```java
catch (org.postgresql.util.PSQLException e) {
  ...
}
```

Other missing or incomplete pgjdbc compatibility areas likely include:

* `PGConnection`
* `PGobject`
* `PGInterval`
* `PGmoney`
* `PGNotification`
* `CopyManager`
* Fastpath APIs
* Large object manager compatibility
* pgjdbc-specific DataSources
* binary transfer properties
* GSS/SSPI-related properties
* socket factory / SSL factory compatibility
* replication-mode behavior
* detailed SQLState and server-error mapping parity

This is fine for an early compatibility layer, but it should not be described as drop-in.

## Static analysis is not strong enough

The build has formatting and coverage setup, but it lacks heavier static analysis.

For this project, I would expect:

* Error Prone.
* NullAway or Checker Framework nullness.
* SpotBugs with security rules.
* Forbidden APIs.
* Revapi or japicmp once public APIs stabilize.
* Dependency vulnerability scanning.
* Reproducible build checks.
* Source control-character checks.
* License and notice checks.
* Coverage gates, not just coverage reports.

The existing `javac -Xlint:all` pass produced warnings, including try-with-resources warnings, raw types, deprecated API use, and missing `serialVersionUID`.

None of those are shocking, but they should be cleaned up.

# 3. What is missing

## Release-blocking infrastructure

Before calling this driver production-grade, the project needs:

1. CI workflow.
2. Full Maven reactor verification.
3. Java version matrix.
4. PostgreSQL version matrix.
5. PgBouncer matrix.
6. TLS matrix.
7. SCRAM / SCRAM-PLUS matrix.
8. Direct TLS tests.
9. Negative auth tests.
10. JDBC conformance suite.
11. Differential tests against pgjdbc.
12. Benchmark suite.
13. Coverage gates.
14. Static analysis gates.
15. Source hygiene gates.

The current project has tests, but it does not yet have enough proof.

## Secure-by-default policy

The project needs an explicit security stance.

Recommended default profile:

```text
TLS: verify-full by default, or at least explicit warning for weaker modes
channel binding: prefer or require
require_auth: enabled by recommended configs
frame/message size limit: bounded by default
password handling: project-owned buffers cleared
logging: no SQL parameter logging by default
cancellation: protocol-aware and race-safe
```

Compatibility modes can exist, but the secure mode should be the default or at least the documented recommended mode.

## JDBC compliance triage

You do not need full JDBC perfection immediately, but you do need a clear classification:

```text
Supported and tested
Supported with known limitations
Explicitly unsupported
Implemented but experimental
```

High-priority JDBC gaps:

* Query timeout.
* Network timeout.
* Multiple result sets.
* Generated keys.
* `setObject` target typing.
* `setNull` type handling.
* `setArray` / `createArrayOf`.
* CallableStatement procedure semantics.
* ResultSet conversion overflow.
* Metadata completeness.
* Batch behavior.
* Statement close / cancel / drain semantics.
* SQLWarning behavior.
* Holdability.
* Savepoint edge cases.
* Auto-commit edge cases.
* Isolation-level behavior.
* Read-only behavior.
* Large object streaming.

## pgjdbc compatibility target definition

The project needs to decide whether `pg-java-pgjdbc-compat` is:

1. A thin property/driver-name adapter.
2. A partial migration aid.
3. A serious drop-in replacement.

Those are different products.

For a serious drop-in replacement, the minimum missing set is large:

* `PSQLException` parity.
* `ServerErrorMessage` parity.
* `PGConnection`.
* `PGobject`.
* custom type registration behavior.
* `PGNotification`.
* `CopyManager`.
* large object APIs.
* pgjdbc DataSource classes.
* property compatibility.
* URL compatibility.
* logger behavior.
* binary transfer compatibility.
* SQLState and exception subclass mapping.
* behavior under frameworks like Hibernate, HikariCP, Spring, jOOQ, Liquibase, Flyway.

Without this, the compatibility module should be described conservatively.

## Differential testing

This is one of the highest-leverage missing pieces.

Build a harness that runs the same logical tests against:

* pgjdbc.
* this driver’s JDBC layer.
* this driver’s native core where applicable.
* optionally libpq/psql behavior for protocol-level cases.

Compare:

* result values.
* null handling.
* type names.
* metadata.
* SQLStates.
* update counts.
* generated keys.
* multiple result behavior.
* warnings.
* transaction state after errors.
* auto-commit behavior.
* timeout behavior.
* cancellation behavior.

This will find more real bugs than manual review.

## Benchmarks

There should be JMH benchmarks for:

* connect startup.
* simple query.
* extended query.
* prepared statement reuse.
* binary vs text decode.
* row streaming.
* large result set scanning.
* small result set latency.
* batch insert.
* COPY in/out.
* array decode.
* numeric decode.
* timestamp decode.
* TLS overhead.
* virtual-thread concurrency.
* PgBouncer transaction pooling.

Compare against pgjdbc, not just internal baselines.

Do not optimize blindly before this exists.

## Protocol 3.2 / PostgreSQL 18 policy

The project appears to care about newer protocol behavior, but this needs a crisp compatibility policy:

* Default to protocol 3.0 unless explicitly negotiated.
* Opt into protocol 3.2 only when the server supports it and the feature is needed.
* Test downgrade behavior.
* Test PgBouncer/proxy behavior.
* Test unknown protocol parameters.
* Test cancellation behavior under both protocol versions.

## Observability

A serious production driver needs structured observability:

* Connection lifecycle events.
* Authentication mode used.
* TLS mode used.
* Channel binding mode used.
* Server version.
* Prepared statement cache stats.
* Query timings.
* Bytes read/written.
* Rows read.
* COPY throughput.
* Cancellation events.
* Broken connection cause.
* Pooler/proxy detection.
* Optional OpenTelemetry integration.

This must avoid logging secrets and raw parameter values by default.

## Extensibility surface

The driver already has the right instinct with type registries and native core separation. It needs a clearly supported SPI for:

* custom codecs.
* custom type lookup.
* custom socket/transport policy.
* TLS material loading.
* tracing/metrics hooks.
* notice handling.
* notification handling.
* authentication extensions if ever needed.
* row mapping above the native core.
* framework adapters.

The SPI should be stable, small, and hard to misuse.

# Highest-priority fixes

## Tier 0: make the project verifiable

These should happen first.

1. Add CI.
2. Run full `mvn verify`.
3. Run integration tests in CI.
4. Add PostgreSQL version matrix.
5. Add PgBouncer job.
6. Add TLS/channel-binding jobs.
7. Fix the literal NUL byte in `CoreConnection.java`.
8. Update the README.
9. Update stale roadmap checkboxes.
10. Fail build on source control characters.
11. Clean `javac -Xlint:all` warnings.

Until this exists, quality cannot be measured reliably.

## Tier 1: fix security and correctness blockers

These are release blockers for a security-forward driver.

1. Set bounded default protocol/message size limits.
2. Revisit default `sslMode`.
3. Loudly document insecure TLS modes.
4. Finish secret zeroing audit.
5. Centralize broken-connection marking for all I/O failures.
6. Validate protocol count fields before encoding.
7. Decide strict-vs-lenient trailing payload policy and test it.
8. Fix array-backed record equality or document identity semantics.
9. Add malicious-server tests for oversized frames, malformed frames, and auth downgrade cases.
10. Add cancellation race tests.

## Tier 2: make JDBC behavior honest

Before claiming JDBC quality, fix:

1. `Statement.setQueryTimeout`.
2. `Connection.setNetworkTimeout`.
3. `setMaxFieldSize`.
4. `setMaxRows` drain/close behavior.
5. Multiple result sets.
6. Generated keys rewriting.
7. `setNull` type handling.
8. `setObject` target type handling.
9. ResultSet numeric overflow checks.
10. Array binding and `createArrayOf`.
11. CallableStatement procedure and INOUT behavior.
12. Stream setter memory behavior.

Also add a JDBC support matrix to the docs.

## Tier 3: define pgjdbc compatibility scope

Fix immediately:

1. `PSQLException` mapping.
2. `ServerErrorMessage` parity.
3. URL/property compatibility documentation.
4. Unsupported property behavior.

Then decide whether to implement the broader pgjdbc extension surface.

## Tier 4: benchmark before optimizing

After correctness gates are in place:

1. Add JMH.
2. Compare against pgjdbc.
3. Measure frame copy cost.
4. Measure `WireChannel.send()` materialization.
5. Measure text vs binary decode.
6. Measure virtual-thread concurrency.
7. Measure COPY.
8. Measure batch insert.
9. Measure PgBouncer behavior.

Only then optimize.

# Recommended next focus

The next focus should not be adding more PostgreSQL features.

The next focus should be:

```text
verification, security defaults, JDBC contract correctness, and compatibility truthfulness
```

More specifically:

1. **Make the build and tests authoritative.**
   Add CI and matrix testing. Without that, every correctness claim is weak.

2. **Close security-default gaps.**
   Bounded message sizes, TLS posture, secret zeroing, and malformed-server tests are more important than new APIs.

3. **Make JDBC behavior either correct or explicitly unsupported.**
   Silent no-ops are worse than missing features.

4. **Fix pgjdbc exception compatibility.**
   If the compat driver does not throw `PSQLException`, many existing applications will not behave correctly.

5. **Build differential tests against pgjdbc.**
   This is the fastest path to finding real compatibility bugs.

6. **Benchmark only after the correctness floor is higher.**
   The architecture is performance-friendly already. The bigger risk right now is being fast and wrong.

# Final assessment

The project has the right bones. The native PostgreSQL architecture is strong, the protocol layer is clean, and the security model is more thoughtful than average. This could become an excellent driver.

But the current project should be treated as **pre-production**. The core is promising; the JDBC layer is incomplete; the pgjdbc compatibility layer is early; the docs are stale; and verification infrastructure is not yet strong enough for a database driver.

The most important engineering decision now is discipline: stop expanding feature breadth until the driver has hard CI, hard correctness gates, secure defaults, and a brutally honest JDBC compatibility matrix.
