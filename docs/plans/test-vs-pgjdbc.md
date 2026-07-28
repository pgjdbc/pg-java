# Plan: run the real pgjdbc test suite against our compat driver

## Goal

Run pgjdbc's own end-to-end test suite -- unmodified, pulled from an arbitrary
pgjdbc git ref -- against our `postgresql-client-pgjdbc-compat` driver, and produce a
single consolidated report of what passed, failed, was skipped, or could not be
run. The pgjdbc tree is not vendored and no source in the pgjdbc checkout is
patched (the harness's `slim-support.py` embeds short excerpts of pgjdbc's
test-support sources as replacement anchors).

Inputs:

- a pgjdbc git ref (branch, tag, or commit hash)
- our final compat jars (`postgresql-client`, `postgresql-client-jdbc`, `postgresql-client-pgjdbc-compat`)
- a target PostgreSQL server version

Output:

- one categorized, baselined report (passed / failed / skipped / excluded)
- a nonzero exit code on new failures so it can gate CI

## Why this is feasible

`postgresql-client-pgjdbc-compat` is a drop-in replacement that provides the public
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

An external, ephemeral harness. No vendored pgjdbc tree, zero source edits in
the pgjdbc checkout, works against any ref including historical ones.

```
inputs: (pgjdbc git ref, compat uber-jar, target PG version)
  1. clone pgjdbc @ ref
  2. start a pgjdbc-prepared Postgres (reuse THEIR provisioning)
  3. classify test files: portable vs internal-referencing
  4. run pgjdbc's Gradle test task via an --init-script that:
       - removes the pgjdbc :pgjdbc main output from the test classpath
       - puts OUR compat uber-jar there instead (it owns org.postgresql.*)
       - swaps the shared test-support (testkit/testFixtures) for a slimmed
         version whose internal-referencing methods use the public surface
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

`TestUtil` and its helpers are themselves pgjdbc test-source files (a `testkit`
module on >= 42.7.13, a `testFixtures` source set before that), and nearly every
test depends on them. They import internal `org.postgresql` types we do not ship
(`core.ServerVersion`, `core.BaseConnection`, `jdbc.PgConnection`, and so on), so
if left unmodified the support does not compile and the whole suite cascades out.
Rather than grow the shipped compat jar to satisfy the test harness, the harness
replaces this shared support with a slimmed version whose internal-referencing
methods are reimplemented against the public surface (see the hybrid decision in
Findings). This is the real lever on how much of the suite is runnable -- getting
the support to compile is the gating precondition, verified before chasing
coverage percentages.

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

## Findings so far (validated against pgjdbc REL42.7.13)

The analytical core (T1-T4) is built under `compat-suites/pgjdbc/` and run against
a real ref. What we learned:

### The shared test support lives in a `testkit` module (layout changed since 42.7.4)

pgjdbc keeps `TestUtil` and the shared annotations/tags/helpers in a separate
source set that the `test` source set depends on. On the older 42.7.4 line this
was a `pgjdbc/src/testFixtures/java` source set; by REL42.7.13 it has moved to a
dedicated `testkit` Gradle module (`testkit/src/main/java`, ~17 files). Either
way it is the compile floor for the whole suite: it is compiled from source
against our uber-jar, and if it does not compile, ZERO tests run. The harness
must point the classifier's fixtures/support root at the correct location for
the ref (autodetect `testkit/src/main/java`, else `pgjdbc/src/testFixtures/java`).

### The testkit floor, and it is a hard gate

testkit references these `org.postgresql` types we do not ship (REL42.7.13):

- Connection semantics: `core.BaseConnection`, `jdbc.PgConnection`,
  `core.ServerVersion`, `core.Version`, `core.TransactionState`,
  `core.QueryExecutor` (transitive via `getQueryExecutor().getIntegerDateTimes()`),
  `core.Oid`, `jdbc.PreferQueryMode`.
- Trivial self-contained utilities: `jdbc.ResourceLock` (extends
  `ReentrantLock`), `util.URLCoder` (java.net), `util.internal.FileUtils`
  (java.io), `util.internal.Nullness` (annotations only).

Until every one resolves, testkit does not compile and nothing runs. On
REL42.7.13: 248 test files, 100 portable with the compat surface we ship today.
(Note the floor set differs from 42.7.4: `jdbc.GSSEncMode` is gone; `Oid`,
`PreferQueryMode`, `URLCoder`, and the `util.internal.*` utilities are new.)

The shared support to slim is not just `TestUtil`: 81 test files extend
`BaseTest4` (which uses `Oid`/`PreferQueryMode`/`Version`/`BaseConnection`), and
the server-version condition classes use `ServerVersion`/`Version`. So the
slimmed support must neutralize `BaseTest4` and the condition classes too, or
those files stay blocked.

### Decision: replace testkit's shared support at harness time (the hybrid)

Rather than grow our shipped compat surface with pgjdbc internals purely so the
test harness compiles, the harness supplies its own slimmed test-support onto
the test compile path, in place of pgjdbc's `testkit`/`testFixtures`. This gets
the floor to zero without polluting the jar we publish, and the per-file
classifier plus compile loop still exclude the genuinely-internal test files.

Why this is sound and not the rejected compile-only shim:

- It does not define a parallel set of `org.postgresql.*` connection types that
  would collide with the real compat jar or make `instanceof` silently false.
  Our `TestUtil` calls only compat's real public surface (`unwrap`, JDBC) and
  standard SQL, so it exercises the real driver path, not a degraded fallback.
- Expanding compat has diminishing returns anyway: shipping `PgConnection` as an
  interface only helps tests that use exactly the methods we put on it; any test
  casting to `PgConnection` and calling a method we omitted fails to compile and
  is excluded regardless. So the shipped-surface road buys a bounded win at a
  permanent cost to what "compat surface" means.

The floor's two categories are handled differently:

- Trivial utilities (`ResourceLock`, `URLCoder`, `FileUtils`, `Nullness`) are
  self-contained and carry no client value. The harness provides them as
  test-support source (or our slimmed `TestUtil` simply stops using them); they
  never enter the shipped jar.
- Connection-semantics methods in `TestUtil` are reimplemented against the
  public surface. Most have faithful public equivalents:

| `TestUtil` method                        | Public implementation                          |
| ---------------------------------------- | ---------------------------------------------- |
| `haveMinimumServerVersion(con, int/Version)` | `con.getMetaData().getDatabaseMajorVersion()` |
| `getStandardConformingStrings(con)`      | `SHOW standard_conforming_strings`             |
| `haveIntegerDateTimes(con)`              | `SHOW integer_datetimes` (always on >= PG10)   |
| `escapeString(con, val)`                 | compat's public `escapeLiteral` on `PGConnection` |
| `getTransactionState(con)` / `assertTransactionState` | dropped (see below) |

### Transaction state: drop it, ship nothing (measured)

`getTransactionState()` / `assertTransactionState(...)` expose IDLE/OPEN/FAILED,
which java.sql does not surface, so we planned to add one accessor to the public
`PGConnection`. Measurement made that unnecessary: all 6 test files that use
these helpers also directly import deep internals (`QueryExecutor`, `TypeInfo`,
`PGXADataSource`, `Fastpath`, `ResultHandler`), so the classifier excludes them
regardless. The accessor would rescue zero test files. So the slimmed support
simply drops those two methods, at zero coverage cost, and compat's shipped
surface stays entirely untouched. Everything else genuinely internal (`Oid`,
`PreferQueryMode`, `QueryExecutor`, `TypeInfo`, etc.) is left to the classifier
to exclude per file.

### The hybrid unblocks the floor (0 -> 100); going past 100 is separate public-surface work

The classifier projects 162/248 portable "if the floor were filled," but that
projection assumes compat *ships* the 11 floor types (the expand-compat road we
rejected). The hybrid does not ship them; it replaces testkit so the suite
compiles and runs at all, taking us from zero-runnable to 100 portable. A test
file that itself imports a floor type (e.g. `import org.postgresql.core.ServerVersion`,
58 files) still does not resolve and stays excluded -- that is expected.

Going beyond 100 is a distinct, later lever: shipping genuinely *public* pgjdbc
API we are currently missing -- `ServerVersion` (58 files), `PGStatement` (9),
`ds.common.BaseDataSource`, `jdbc.AutoSave`, `jdbc.EscapeSyntaxCallMode`. Each is
evaluated on client-value merits, independent of the test harness, and is not a
prerequisite for the harness to run. The purely-internal floor types are never
shipped.

### Deriving the slimmed support from the checkout, to bound per-ref drift

`TestUtil` has ~80 public methods called across hundreds of test files; our
replacement must match all those signatures or MORE tests fail to compile. So we
do not hand-write it from scratch. The harness takes the checkout's real
testkit/testFixtures support and surgically neutralizes only the few
internal-referencing methods (rewrite to the public impls above; drop the
transaction-state helpers), leaving the rest intact. That way the support auto-tracks upstream drift and we maintain only the
small neutralization patch, not the whole surface. The test files themselves stay
pgjdbc's, unmodified.

### Status against the task list

- Done: T1-T4 (skeleton, uber-jar profile, symbol extractor, classifier), T4a
  (testkit/testFixtures autodetection), T5a (slim-support.py), T5
  (harness.init.gradle.kts), T6 (compile-and-exclude loop, parse-compile-errors.py),
  T7 (floor check), T8 (DB provisioning, reusing pgjdbc's compose stack, with an
  `--external-db` path), T9 (run under the init script), T10 (report.py aggregator).
- The full pipeline runs end-to-end against REL42.7.13 + PostgreSQL 16. Chain:
  248 test files -> 100 static-portable -> slimmed support compiles against the
  compat uber-jar (floor 11 -> 0) -> init script swaps the uber-jar for `:pgjdbc`
  main and the slim support for `testkit` -> compile loop excludes 37 more files
  over 4 passes -> 63 test files run -> **3609 testcases: 3565 passed, 0 failed,
  44 skipped**. Zero runtime failures: compat gaps surface as missing methods
  (compile-excluded), so the runnable set is naturally where compat's behavior
  holds. Each of the 185 excluded files is annotated with its reason.
- Compat gaps the suite surfaced, then fixed on their merits (genuine public
  pgjdbc API, not test-gaming):
  - `PGProperty.getOrDefault(Properties)` -- pgjdbc's current API; `get` is its
    deprecated alias.
  - The public core/jdbc value types compat had omitted: `core.Oid` (+ `core.Version`),
    `core.ServerVersion`, `jdbc.PreferQueryMode`, `jdbc.EscapeSyntaxCallMode`,
    `jdbc.AutoSave`. These were the highest impact-vs-effort exclusions. Shipping
    them took static-portable 100 -> 159 and runnable files 63 -> 70; pgjdbc's own
    `ServerVersion`/`Oid` unit tests now run against the reimplementations and pass.
    (The static jump far exceeds the +7 runnable because most importers of these
    types also touch deeper internals and stay compile-excluded -- as expected.)
  - Current baseline (REL42.7.13/PG16): 248 files, 70 run, 178 excluded; 3865
    testcases -> 3821 passed, 0 failed, 44 skipped.
- T11 (baseline + CI gate) is done: the REL42.7.13/PG16 baseline is committed and
  `gate.py` exits nonzero on any regression (new failure or newly-excluded file).
- A preflight step connects to the server with the compat driver itself before the
  run, so a down/misconfigured server fails fast instead of turning every test into
  a connection error that reads as a compat regression.
- T12 (ephemeral container) and T13 (docs) are done: `run-in-container.sh` + the
  runner `Dockerfile` run the whole flow in a throwaway container (inputs: just the
  ref and the uber-jar), reusing pgjdbc's compose provisioning through the host
  Docker socket; the README documents usage, the report, and the baseline workflow.
- All tasks T1-T13 complete. The natural next step is breadth: run the ref x
  PG-version matrix and baseline each cell (the harness was built for exactly this).

### The coverage-expansion round (2026-07): 70 -> 134 files, failures still zero

A dedicated round attacked the excluded list on three fronts, in order of
cost-per-file (grounded in the compile-excluded.json blocker table, now
aggregated automatically as `top_blockers` in every report):

1. **Test-only harness fixes (zero shipped surface), 70 -> 97 files.** The
   biggest single lever was self-inflicted: slim-support had dropped the
   `Version`-typed `TestUtil.haveMinimumServerVersion` /
   `assumeMinimumServerVersion` helpers back when compat did not ship
   `core.Version`/`ServerVersion` -- but it does now, so the helpers were
   restored (delegating to the int overload over JDBC metadata) and ~20
   statically-clean files that called them compiled again (both
   DatabaseMetaDataTests, Jdbc3CallableStatementTest, NotifyTest, TypesTest,
   UpdateableResultTest, the GetObject310 pair, ...). Same story for BaseTest4's
   `preferQueryMode` field/setter (PreferQueryMode ships now). Two classifier
   gaps fixed: the available set now includes the types slim-support itself
   provides (via `--provided-source-root`), and nested-type imports
   (`BaseTest4.BinaryMode`) resolve through their enclosing type. `util.GT` and
   `util.ClassUtils`/`ClassLoaderStrategy` joined the trivial-utils list.
2. **Shipped compat API on its merits, 97 -> 127 files.** All genuine public
   pgjdbc API, each verified for a real rescue set first (the new
   `classify.py --assume-symbols` what-if mode quantifies a candidate before any
   code is written): `PGStatement` + a statement proxy ring mirroring the
   connection one; `copy.PGCopyInputStream`/`PGCopyOutputStream` with
   CopyIn/CopyOut/CopyOperation reshaped into pgjdbc's interface hierarchy;
   `util.ByteStreamWriter`/`ByteBufferByteStreamWriter`;
   `util.PGmoney`/`PGtokenizer`; `ds.common.BaseDataSource` (+ `PGObjectFactory`
   JNDI factory) with `PGSimpleDataSource` rebased onto it,
   `ds.PGConnectionPoolDataSource`, and `xa.PGXADataSource` (thin delegates to
   the native pool/XA sources); the missing `PSQLState` constants
   (WRONG_OBJECT_TYPE, DATA_TYPE_MISMATCH, QUERY_CANCELED,
   NUMERIC_CONSTANT_OUT_OF_RANGE); `PGProperty.REQUIRE_AUTH` (mapped to core
   `require_auth`) and `CLASS_LOADER_STRATEGY`; the missing `PGline`
   constructors, `PGInterval.add/scale`, `CopyManager.copyIn(String,
   ByteStreamWriter)` and Reader/Writer overloads, and `LargeObject`
   streams/truncate (with `lo_truncate`/`lo_truncate64` added to core
   `PgLargeObject` on its merits). `PGConnection` gained wired
   `getPreferQueryMode` / `set/getPrepareThreshold` / `set/getDefaultFetchSize`
   (vendor settings seeded from the connection properties; statements inherit
   them through the new proxy).
3. **The curated test-file overlay (`patch-tests.py`), 127 -> 134 files.** The
   remaining crown jewels (StatementTest, PreparedStatementTest, ConnectionTest,
   CopyTest, TimestampTest, GetObjectTest, XADataSourceTest) import internals
   for only a few of their methods. The harness copies each into a work-dir
   overlay with exactly those members stripped -- the same strict-anchor,
   fail-loudly discipline as slim-support; the checkout is never modified -- and
   the report annotates each as "ran N of M test methods". Across the seven
   files only 14 of 223 test methods are dropped.

Deliberate non-goals, re-confirmed by measurement: replication, GSS/SSPI,
fastpath, adaptive fetch, `PGProperty.SOCKET_FACTORY`/`CONNECT_EXECUTOR`/
`ALLOW_ENCODING_CHANGES` (the driver does not honor them -- shipping the
constants would only convert honest exclusions into runtime failures), the
legacy `org.postgresql.jdbc2.optional` package, `PGPoolingDataSource`
(deprecated upstream), and the `ssl.*` verifier internals (a what-if run showed
2 rescued files, both testing pgjdbc's own verifier implementations).
Follow-up candidate with real client value: `PGResultSetMetaData` (rescues
ResultSetMetaDataTest; needs a metadata proxy ring plus base-table wiring).

A follow-up fruit-picking round added, in order of cost per file: the legacy
`org.postgresql.jdbc2.optional` aliases (SimpleDataSource, ConnectionPool --
still shipped by pgjdbc and referenced by old JNDI configs; +3 files), overlay
entries for IsValidTest, jdbc4 ArrayTest, and DriverTest (+3 files, losing
almost no methods), and real `socketFactory`/`socketFactoryArg` support in
core (per-connection javax.net.SocketFactory for the main and cancel sockets,
pgjdbc semantics; +5 files including pgjdbc's own SocketFactoryTestSuite
validating the feature). Compile-side state: 248 files, 145 run (10
overlay-patched), 103 excluded, dominated by genuinely-internal unit tests
(core/v3 parsers, the ArraysTest family over the internal array encoder,
internal util classes) plus the non-goal features above.

### The identity-guard correction (2026-07-09): the runtime numbers were vacuous

A harness-owned driver-identity guard (static classpath scan + in-JVM
assertions, run as part of every suite execution) caught, on its very first
firing, that the test JVM had been running REAL pgjdbc's main classes all
along: pgjdbc's jvm-test-suite plugin captures the Test task classpath by
object reference at configuration time, so the init script's source-set
rewiring never reached the task. Every "0 failed" runtime figure above
measured pgjdbc against itself; all compile-side data (classification, floor,
exclusions, runnable-file counts) was genuinely against the compat surface and
stands.

With the task classpath actually swapped, the first honest full run produced
the real baseline: 7093 testcases -> 4195 passed, 2844 failed, 54 skipped (see
compat-suites/pgjdbc/KNOWN-FAILURES.md for the ranked clusters; RefCursorFetch
alone is 1536). Getting that run to complete at all flushed out and fixed
three hang-class driver bugs, each now regression-tested: the one-shot login
deadline orphaning the sslmode=prefer retry, isValid(0) clearing the standing
network timeout, and transaction boundaries refusing (rather than closing) an
open streaming cursor -- the last of which leaked connections and server-side
locks that deadlocked entire runs. It also drove two spec-level JDBC-layer
changes: default (fetch-size 0) result sets are materialized at execute time
so result sets interleave across statements per the JDBC contract, and
pgjdbc's negative-prepareThreshold sentinel is translated in the compat layer
while core stays strict.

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
- [x] T4a. Support-root detection: locate the shared test-support set for the ref
  (`testkit/src/main/java` on >= 42.7.13, else `pgjdbc/src/testFixtures/java`) and
  feed it to the classifier as the fixtures/support root so its non-shipped
  `org.postgresql` types are reported as the floor.
- [x] T5. Gradle init script (Kotlin DSL): remove `:pgjdbc` main from the test
  classpath, add the compat uber-jar (plus an slf4j binding), and apply
  `sourceSets.test.java.exclude(...)` from T4.
- [x] T5a. Slimmed test-support injection (the hybrid): replace pgjdbc's
  testkit/testFixtures support (`TestUtil`, `BaseTest4`, the server-version
  condition classes) on the test compile path with a version derived from the
  checkout whose internal-referencing methods are neutralized to public
  implementations (JDBC + `SHOW`) and whose transaction-state helpers are
  dropped, so the floor drops to zero. No compat change is required (measurement
  showed the transaction-state accessor rescues zero test files); the shipped jar
  stays untouched.
- [x] T6. Iterative compile-and-exclude loop: compile, parse errors, extend the
  exclude set, repeat to convergence; merge into the T4 list.
- [x] T7. Test-support floor check: confirm the (slimmed) shared support compiles
  against compat; report any remaining missing public symbol as a blocking gap.
- [x] T8. Database provisioning: start a pgjdbc-prepared Postgres for the target
  version by reusing the checkout's own provisioning; wire connection env into
  the run.
- [x] T9. Test run: execute pgjdbc's Gradle test task under the init script and
  capture JUnit XML plus the exclude list.
- [x] T10. Report aggregator: post-process results into the four buckets
  (passed / failed / skipped / excluded), stamped with ref + PG version +
  compat version.
- [x] T11. Baseline + CI gate: store a baseline, diff against it, and exit
  nonzero on new failures.
- [x] T12. Ephemeral container packaging: run the whole flow in a throwaway
  container so inputs are just the ref and the jars.
- [x] T13. Documentation: usage, how to read the report, and how to update the
  baseline.
