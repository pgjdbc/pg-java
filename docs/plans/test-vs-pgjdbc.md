# Plan: run the real pgjdbc test suite against our compat driver

## Goal

Run pgjdbc's own end-to-end test suite -- unmodified, pulled from an arbitrary
pgjdbc git ref -- against our `pg-java-pgjdbc-compat` driver, and produce a
single consolidated report of what passed, failed, was skipped, or could not be
run. No pgjdbc source is copied into this repo, and no source in the pgjdbc
checkout is patched.

Inputs:

- a pgjdbc git ref (branch, tag, or commit hash)
- our final compat jars (`pg-java-core`, `pg-java-jdbc`, `pg-java-pgjdbc-compat`)
- a target PostgreSQL server version

Output:

- one categorized, baselined report (passed / failed / skipped / excluded)
- a nonzero exit code on new failures so it can gate CI

## Why this is feasible

`pg-java-pgjdbc-compat` is a drop-in replacement that provides the public
`org.postgresql.*` surface that real clients use -- `Driver`, `PGConnection`,
`PGProperty`, the COPY API, the public `util` types, and so on. Our internal
classes differ, because compat is layered on top of our own jdbc/core drivers,
but the public interface is meant to be pgjdbc-compatible. pgjdbc tests that
touch only that public surface can compile and run against compat. Tests that
reach into pgjdbc internals cannot, and must be excluded.

## The crux: this is a compile-time problem, not a runtime-skip problem

pgjdbc's tests live in one large source set. A single test file that imports an
internal pgjdbc class we do not ship (for example `org.postgresql.core.QueryExecutor`)
will fail `compileTestJava`, and Gradle aborts the entire run before any test
executes. So "skip internal tests" cannot be a runtime `@Disabled` decision. We
must prevent the internal-referencing test files from being compiled at all,
then run everything else. The whole design is organized around that fact.

## Approach

An external, ephemeral harness. Zero code copied, zero source edits in the
pgjdbc tree, works against any ref including historical ones.

```
inputs: (pgjdbc git ref, compat uber-jar, target PG version)
  1. clone pgjdbc @ ref
  2. start a pgjdbc-prepared Postgres (reuse THEIR provisioning)
  3. classify test files: portable vs internal-referencing
  4. run pgjdbc's Gradle test task via an --init-script that:
       - removes the pgjdbc :pgjdbc main output from the test classpath
       - puts OUR compat uber-jar there instead (it owns org.postgresql.*)
       - excludes the internal-referencing files from the test source set
  5. aggregate JUnit results -> one categorized, baselined report
```

### The compat driver artifact: a single shaded uber-jar

The harness consumes the compat driver as one shaded uber-jar
(`org.postgresql:postgresql:<version>` coordinates), not the loose multi-module
classpath. Rationale:

- A pgjdbc drop-in ships as a single jar in practice (users swap one file), so
  the uber-jar is what we actually publish -- testing it is testing what we ship.
- It is the same artifact the Hibernate, jOOQ, and Spring harnesses need for
  GAV-shadow substitution, so all four harnesses take one identical input built
  once.
- One jar means no dependency resolution at harness time and no risk of a
  transitive version drifting between test and ship.

Build caveats, all one-time setup: do not relocate `org.postgresql` (that
namespace is the point); merge `META-INF/services/java.sql.Driver` so
`DriverManager` auto-loads our `Driver`; scope `slf4j-api` as `provided` so it
does not collide with a host framework's slf4j (the harness supplies a binding
on the test classpath); and gate the shade behind a Maven profile so a plain
`mvn` build stays untouched.

The init script itself is written in Kotlin DSL (`.gradle.kts`) to match
pgjdbc's own build idiom. It lives only in the ephemeral harness and never
enters our Maven build, so the repo's no-Kotlin-in-our-build rule is preserved.

### Why the compat driver makes the swap clean

Because compat *is* `org.postgresql.*`, we do not build or include pgjdbc's
`:pgjdbc` main jar at all. Consequences:

- Only one `org.postgresql.Driver` on the classpath (ours). No split-package or
  duplicate-class ambiguity.
- `TestUtil.openDB()` goes through `DriverManager` and the `jdbc:postgresql:`
  URL, so our driver is exercised automatically. No seam or hook is needed
  inside pgjdbc for the swap. This is the reason the harness can target
  arbitrary refs.

### Injection point: a Gradle init script

pgjdbc is a Gradle (Kotlin DSL) build with a nontrivial plugin stack. Reusing
their build per ref gets the correct JUnit and test dependency versions for
that ref for free. A `gradle --init-script harness.init.gradle.kts` lets us
reconfigure the `test` task classpath and `sourceSets.test.java.exclude(...)`
without touching a single file in the checkout, which satisfies "make the
necessary changes but do not patch the repo."

### The hard part: classifying portable vs internal, in two layers

1. Static import scan (primary). Enumerate the public symbols our compat jars
   actually export (walk the jars). For each `src/test/**/*.java`, parse its
   imports; if it references any `org.postgresql.*` type not in that exported
   set, mark the file internal and exclude it. Fast, deterministic, and it
   records the reason (which symbol) for the report.

2. Iterative compile-and-exclude (safety net). The static scan misses
   fully-qualified references and inherited or method-level uses. After the
   scan, attempt compile; on failure, parse `compileTestJava` errors, add the
   offending files to the exclude set, and repeat until it compiles. Converges
   in a few passes and catches what the scan missed.

Persist the resulting exclude list per ref so runs are reproducible and
diffable.

### The shared test-support floor

`TestUtil` and its helpers are themselves pgjdbc test-source files, and nearly
every test depends on them. They import public types like `PGProperty`,
`util.PSQLState`, `core.ServerVersion`. If our compat surface does not cover
what the shared test infrastructure imports, `TestUtil` gets excluded and
almost everything cascades out. So "compat exports everything the test-support
core needs" is a gating precondition, and the real lever on how much of the
suite is runnable -- verify it before chasing coverage percentages.

### Database provisioning: reuse pgjdbc's, do not hand-roll

pgjdbc's suite needs a specifically prepared server: a `test` db and user, plus
`postgresql.conf` and `pg_hba.conf` tweaks for replication (`wal_level=logical`),
prepared transactions, SSL certs, SCRAM/auth tests, and custom types. That
provisioning lives in the pgjdbc repo at each ref (their docker/CI prep). Reuse
it from the checkout rather than reconstructing it, so it stays correct as we
move across refs. Tests whose server feature is absent will assumption-skip and
land in the report as "skipped," which is expected.

### Consolidated report

Run through the JUnit Platform and post-process the JUnit XML into a single
summary with four buckets -- the categorization is the whole point:

- passed
- failed -- real compat gaps, the signal we care about
- skipped (assumption) -- server version or feature not present
- excluded (internal) -- could not compile against compat, annotated with the
  offending internal symbol

Add a baseline diff plus nonzero exit on new failures so it can gate CI. Stamp
the report with the pgjdbc ref, PG version, and compat jar version.

## On "add code to pgjdbc"

The core path should not depend on it. Anything added upstream will not exist on
the arbitrary or historical refs we want to target, so we would lose the main
capability. And it is not needed: the DriverManager URL is already the
substitution seam. The only thing worth optionally upstreaming later is a
`@Tag("requiresInternalApi")` on internal-only tests to make exclusion
deterministic going forward -- a nice-to-have on top of the classifier, never a
dependency.

## Alternatives rejected

- Keep the pgjdbc main jar on the classpath too (so internals compile) and swap
  the driver at runtime. Two `org.postgresql.Driver` classes means
  duplicate-class ambiguity, and internal tests would `ClassCastException`
  downcasting to pgjdbc's `BaseConnection` anyway. We still exclude them, now
  with more noise. Worse than not including main at all.
- Curated deny-list only. Brittle across refs and stale the moment pgjdbc adds
  tests. Fine as a supplement (force-skipping known-flaky or environment-specific
  tests), not as the mechanism.
- Fork pgjdbc and rebase onto each ref. Reintroduces per-ref maintenance and
  drifts from "arbitrary commit hash." The init-script approach gets the same
  result with none of the rebase upkeep.

## Findings so far (validated against pgjdbc REL42.7.4)

The analytical core (T1-T4) is built under `compat-suites/pgjdbc/` and run against
a real ref. What we learned:

### The shared test support lives in a testFixtures source set

pgjdbc keeps `TestUtil` and the shared annotations/tags in a separate
`pgjdbc/src/testFixtures/java` source set that the `test` source set depends on.
The classifier must treat testFixtures-defined types as available (or every
`TestUtil` import looks missing), and testFixtures is itself the compile floor:
it is compiled from source against our uber-jar, so if it does not compile,
nothing runs.

### The fixtures floor is 7 internal types, and it is a hard gate

testFixtures imports 7 org.postgresql types we do not ship:

- `core.ServerVersion`, `core.TransactionState`, `core.Version`
- `jdbc.GSSEncMode`, `jdbc.ResourceLock`
- `core.BaseConnection`, `jdbc.PgConnection`

Until these resolve, testFixtures does not compile and ZERO tests run. On
REL42.7.4: 245 test files, 105 portable with what compat ships today, and a
filled floor would lift that to 140/245. (There is also a transitive member the
import scan cannot see: `getQueryExecutor().getIntegerDateTimes()`, which pulls
in a minimal `core.QueryExecutor`.)

### A compile-only shim is not viable: the floor types are runtime-exercised

`TestUtil` uses all 7 through live objects, not as compile-only references:
`con instanceof PgConnection` then `((PgConnection) con).escapeString(...)` /
`.haveMinimumServerVersion(...)` / `.getQueryExecutor()...`, plus
`((BaseConnection) conn).getTransactionState()`, `new ResourceLock().obtain()`,
`GSSEncMode.of(props).value`, `ServerVersion.v9_1`. A separate compile-only shim
would define different types, so `instanceof` is false and `TestUtil` silently
takes its degraded fallback branch: green tests exercising the wrong path, which
is worse than a red build. A shim would also collide on the `org.postgresql.*`
package with the real compat jar. So the floor types must be real, shipped
compat surface.

### The real decision is a boundary, not shim-vs-real

Which `org.postgresql` types are shipped compat surface, vs which tests are
excluded as genuinely internal:

- Ship side (add to compat): the small, stable, client-facing surface the
  fixtures exercise -- `PgConnection`/`BaseConnection` (clients already cast to
  these), `ServerVersion`, `TransactionState`, `Version`, `GSSEncMode`,
  `ResourceLock`, minimal `QueryExecutor`.
- Exclude side (leave to the harness): deep internals that differ across
  versions and carry no client-visible signal -- `QueryExecutor` internals,
  `Oid`, `TypeInfo`, internal `PreferQueryMode`, etc. Tests reaching these are
  testing pgjdbc's guts.

This is also the cleanest multi-version story: one source of truth (the shipped
jar), and the harness absorbs version drift automatically -- new internal-only
tests self-exclude via the classifier and the compile loop, while genuinely new
client-facing needs surface as new floor findings to consider adding.

### Filling the floor is confined to compat and is backed by existing driver state

Compat already ships the public `org.postgresql.PGConnection` via
`PgConnectionImpl`, which wraps our native connection (`PgConnections.wrap`) and
can `unwrap` to `com.jackdb.pgjava.core.CoreConnection`. Every method the floor
needs is already backed by driver state, so the work is adapter/delegation in
the compat module only -- the native core is untouched (keeps JDBC out of core
per AGENTS.md):

| Needed method                          | Backed by (already exists)                          |
| -------------------------------------- | --------------------------------------------------- |
| `haveMinimumServerVersion(int/Version)`| `CoreConnection.capabilities().serverVersion()`     |
| `getStandardConformingStrings()`       | `SessionState.standardConformingStrings()`          |
| `escapeString(String)`                 | compat `PgConnectionImpl.escapeLiteral(...)`        |
| `getTransactionState()`                | `CoreConnection.transactionStatus()`                |
| `getQueryExecutor().getIntegerDateTimes()` | `SessionState.integerDatetimes()`               |
| `addWarning(...)` (1 test)             | connection warning chain via notices                |

Model `core.BaseConnection` and `jdbc.PgConnection` as INTERFACES that
`PgConnectionImpl` implements (safe: no test constructs `new PgConnection(...)`).
Back `haveMinimumServerVersion` off the parsed `capabilities().serverVersion()`,
not the separate raw-string re-parse in `PgDatabaseMetaData` (two parallel
version sources exist; prefer the canonical parsed one). One small uncertainty:
`QueryExecutor.useBinaryForSend/Receive(oid)` per-oid decisions -- default or
exclude the single file that uses them if the driver does not expose that.

### Build order for filling the floor (all inside pg-java-pgjdbc-compat)

1. Value types: `org.postgresql.core.{ServerVersion, TransactionState, Version}`,
   `org.postgresql.jdbc.{GSSEncMode, ResourceLock}`.
2. `org.postgresql.core.QueryExecutor` + `core.BaseConnection` (interfaces).
3. `org.postgresql.jdbc.PgConnection` (interface extends `BaseConnection`); make
   `PgConnectionImpl` implement it, delegating to the unwrapped `CoreConnection`.
4. Rebuild the uber-jar, re-run the harness, confirm the fixtures floor drops to
   zero and the portable count jumps.

### Status against the task list

- Done: T1 (skeleton), T2 (uber-jar profile), T3 (symbol extractor), T4
  (classifier). T7's floor detection and blocking-gap report are implemented;
  actual fixtures-compile verification lands with the floor fill + compile loop.
- Next: fill the fixtures floor in compat (above), then T5/T6 (init script +
  compile loop), then T8-T11 (DB, run, report, gate).

## Tasks

- [x] T1. Harness skeleton: a script taking (pgjdbc ref, compat jars, PG
  version) that shallow-clones pgjdbc at the ref into a work dir and validates
  inputs.
- [x] T2. Compat uber-jar build hook: build the shaded compat uber-jar
  (`org.postgresql:postgresql:<version>`, `slf4j-api` provided, service file
  merged, no `org.postgresql` relocation) behind a Maven profile, and expose its
  path to the harness.
- [x] T3. Exported-symbol extractor: walk the compat uber-jar and emit the set
  of public `org.postgresql.*` types it provides.
- [x] T4. Static import scanner: parse every `src/test/**/*.java`, classify
  portable vs internal against T3's set, and emit an exclude list with a reason
  per excluded file.
- [ ] T5. Gradle init script (Kotlin DSL): remove `:pgjdbc` main from the test
  classpath, add the compat uber-jar (plus an slf4j binding), and apply
  `sourceSets.test.java.exclude(...)` from T4.
- [ ] T6. Iterative compile-and-exclude loop: compile, parse errors, extend the
  exclude set, repeat to convergence; merge into the T4 list.
- [ ] T7. Test-support floor check: confirm `TestUtil` and shared helpers
  compile against compat; report any missing public symbol they need as a
  blocking gap.
- [ ] T8. Database provisioning: start a pgjdbc-prepared Postgres for the target
  version by reusing the checkout's own provisioning; wire connection env into
  the run.
- [ ] T9. Test run: execute pgjdbc's Gradle test task under the init script and
  capture JUnit XML plus the exclude list.
- [ ] T10. Report aggregator: post-process results into the four buckets
  (passed / failed / skipped / excluded), stamped with ref + PG version +
  compat version.
- [ ] T11. Baseline + CI gate: store a baseline, diff against it, and exit
  nonzero on new failures.
- [ ] T12. Ephemeral container packaging: run the whole flow in a throwaway
  container so inputs are just the ref and the jars.
- [ ] T13. Documentation: usage, how to read the report, and how to update the
  baseline.
