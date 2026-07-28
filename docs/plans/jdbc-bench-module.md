# Plan: `postgresql-client-bench` -- a driver-agnostic JDBC benchmark module

Status: **built and in use.** The module ships, `scripts/benchmark.sh` drives it, and
its results are the `docs/benchmarks/pgjava-vs-pgjdbc-*.md` series. Kept as the design
record -- what the workloads are shaped to measure and why -- not as a live checklist:
the boxes below were never ticked as the work landed, and the running status is in
[`overall.md`](overall.md). Read an unticked box here as "see overall.md", not as
"not done".


Bring a standalone `jdbc-bench` tool (a pre-existing harness that lived outside
this repo) in as a sibling Maven module so we can benchmark **pg-java vs pgjdbc** on
equal footing. It measures the *driver*, not the database: every workload is shaped so
driver-side work (protocol encode/decode, statement prep, param bind, ResultSet
materialization, type marshalling, batch assembly) dominates while the server does as
little as possible.

This serves the plan's **N5 "measure-first"** mandate directly: N5.1 (explicit pgjdbc
comparisons across all key paths + a high-concurrency virtual-thread scenario), N5.6
(differential harness vs pgjdbc), and the N5 exit criterion ("a committed, reproducible
benchmark report shows parity-or-better"). It is the *macro / real-workload* complement
to the JMH micro-benchmarks N5.1 also calls for.

## Status

LANDED (module works end-to-end): B0 scaffolding + dependency governance (picocli /
HdrHistogram / Testcontainers-core managed in the parent pom, recorded in the
`docs/dependencies.md` license gate; enforcer convergence, spotless, and the jacoco 20%
gate all pass); B1 the full driver-agnostic core; B2 all ~20 workloads (generic +
PG-specific copy/copy-out/listen-notify); B4 pure-logic unit tests. The shaded
`postgresql-client-bench.jar` builds via `mvn package` and the CLI runs (`--help`, `--version`,
argument validation verified). B3 additions folded in early: `--virtual-threads` and
`--label`. `mvn verify` is green across the reactor.

REMAINING (follow-up): B3 run scripts (`pg-java` classpath helper +
`run-pgjava-vs-pgjdbc.sh` matrix), an optional Testcontainers smoke IT under the
`integration-tests` profile, and the committed pg-java-vs-pgjdbc comparison report (the
N5 exit artifact) once the driver is functionally complete enough to run the full suite.

## 0. Source of truth and what we reuse

The external tool is mature and well-factored; we copy most of it. Key pieces:

- **Driver-agnostic loading** (`db/ConnectionFactory.java`): the driver is NEVER bundled.
  Loaded either from the classpath (via `DriverManager`) or dynamically from
  `--driver-jar` paths through a `URLClassLoader` whose parent is the system loader (so
  `java.sql.*` resolves) and which discovers `java.sql.Driver` via `ServiceLoader`.
- **Reflective PostgreSQL API** (`db/PgApi.java`): COPY and async notifications are
  reached purely reflectively off the *connection's own* class loader --
  `Class.forName("org.postgresql.PGConnection", ..., c.getClass().getClassLoader())` then
  `c.unwrap(iface)`, then cached `Method` handles for `getCopyAPI().copyIn/copyOut` and
  `getNotifications()`. No compile-time dependency on any driver.
- **Workload SPI** (`workload/Workload.java`): `setup(Connection,ctx)` /
  `runOnce(Connection,ThreadState) -> opsCount` / `teardown`, plus flags
  `managesOwnConnection`, `usesWriteTable`, `dirtiesReadTable`.
- **Runner / WorkerLoop**: discarded warmup phase then `--repeat` measured phases; workers
  synchronized on a start latch; thread-local `HdrHistogram`, merged after the run.
- **Metrics**: `HdrHistogram` latency (p50/p99/max), ops/sec, and **bytes/op** via the
  HotSpot `com.sun.management.ThreadMXBean` thread-allocation counter (often a sharper
  driver discriminator than latency; `n/a` on non-HotSpot).
- **Reporters**: `table` / `json` / `csv`, self-describing (driver name+version, db
  version from `DatabaseMetaData`, thread/conn counts, mode, warmup, baseline RTT).
- **Managed server** (`db/ManagedPostgres.java`): Testcontainers *core* `GenericContainer`
  (NOT the testcontainers-postgresql module -- its JDBC wait strategy needs a driver on
  the parent classloader we never have) for `--pg`, with fsync/synchronous_commit off.
- **Schema** (`db/SchemaManager.java`): two UNLOGGED tables `bench_data` (read) and
  `bench_ingest` (write); reset between workloads (truncate writer / `VACUUM ANALYZE`
  reader) outside the timed loop so results are order-independent.
- **CLI** (`cli/BenchCommand.java`, picocli): the full option surface (see the tool README).
- **Matrix scripts** (`scripts/run-pgjdbc.sh`, `run-pg-matrix.sh`, `pg-docker.sh`).

### Validated compatibility (why this works against us)

The reflective `PgApi` keys off `org.postgresql.PGConnection`, which
**`postgresql-client-pgjdbc-compat` provides**. Confirmed signature parity:

- compat `CopyManager.copyIn(String, InputStream) -> long` and
  `copyOut(String, OutputStream) -> long` match `PgApi`'s reflected methods.
- compat `PGConnection.getNotifications() -> PGNotification[]` matches.

So `copy`, `copy-out`, `listen-notify` run against **pg-java-compat and pgjdbc**
unchanged. The pure-JDBC workloads run against **all three** driver surfaces
(pg-java-native, pg-java-compat, pgjdbc).

### Driver-surface / workload coverage matrix

| Workload group | pg-java-native (`org.postgresql.client.jdbc.PgDriver`) | pg-java-compat (`org.postgresql.Driver`) | pgjdbc |
| --- | --- | --- | --- |
| Generic JDBC (connect, select-*, prepared, insert, update, returning, batch-insert, types, stream, metadata, tx, fat-tx, mixed) | yes | yes | yes |
| PG-specific via `org.postgresql.PGConnection` (copy, copy-out, listen-notify) | **no** (native driver does not expose `org.postgresql.*`) | yes | yes |

To benchmark pg-java's COPY/NOTIFY, run the **compat** driver. (A future native-API
workload set is optional; see Phase B3, kept out of the agnostic core.)

## 1. Design decisions (project-fit)

1. **New module `postgresql-client-bench`**, packaging `jar`, group `org.postgresql.client`, base
   package `org.postgresql.client.bench` (NOT `io.bench`). Build-only / **not published**
   (like `postgresql-client-coverage`): mark it so release tooling skips it.
2. **No `module-info.java`.** This is an application, not a consumed library, and its
   whole job is to load a driver reflectively through a `URLClassLoader` and shade into a
   runnable jar -- all of which fight JPMS. It stays classpath-based. Document this as a
   deliberate, localized exception to "module-info per module" (ADR-0002); no other module
   depends on it, so the strict library layering is unaffected.
3. **Zero driver dependency.** Unlike the upstream pom (which declared pgjdbc `provided`
   for no real reason -- `PgApi` is fully reflective), we depend on **no** driver at
   compile time. This keeps it genuinely agnostic and keeps pgjdbc out of our reactor's
   dependency graph and license surface.
4. **Java 21** (project baseline; upstream is 17 -- bump is free).
5. **Reactor participation.** Added to the parent `<modules>`. A plain `mvn test` will now
   also build the bench; keep it green under the enforcer, spotless, ASCII, and coverage
   gates (Phase B0/B4). Its Testcontainers-backed `--pg` path is exercised only under the
   `integration-tests` profile, never in a plain offline `mvn test`.

## 2. Checklist

### Phase B0 -- Module scaffolding and dependency governance (the hard part)

- [ ] Create `postgresql-client-bench/` with a `pom.xml` inheriting the parent; `packaging=jar`,
      `finalName=postgresql-client-bench`.
- [ ] Add `postgresql-client-bench` to the parent `<modules>` (after `postgresql-client-pgjdbc-compat`,
      before or after `postgresql-client-coverage`).
- [ ] **Dependencies** (all must pass the enforcer `dependencyConvergence`,
      `banDuplicatePomDependencyVersions`, `reactorModuleConvergence`):
  - [ ] `info.picocli:picocli` -- add a `<picocli.version>` property + a
        `dependencyManagement` entry in the parent pom.
  - [ ] `org.hdrhistogram:HdrHistogram` -- add version property + managed entry.
  - [ ] `org.testcontainers:testcontainers` (core only) at **compile/runtime** scope so it
        shades in for `--pg`. Already aligned by the existing `testcontainers-bom` import in
        parent `dependencyManagement`. RISK: the project currently uses Testcontainers only
        at *test* scope; a compile-scope pull drags docker-java into the bench's runtime
        graph -- verify `mvn -o -pl postgresql-client-bench dependency:tree` converges (do NOT use
        `-pl` in the loop's normal build; this is a one-off diagnostic). If convergence
        fails, pin the offending transitive (jackson, docker-java, slf4j) in
        `dependencyManagement`.
  - [ ] Decide the slf4j binding for the bench runtime (docker-java/testcontainers log via
        slf4j). Use `slf4j-simple` (already managed, test-scoped today) at runtime scope in
        the bench, or `slf4j-nop`, to avoid a "no binding" warning. Keep it out of the
        published driver artifacts (it is bench-only).
- [ ] **License gate**: add a `postgresql-client-bench` section to `docs/dependencies.md` recording
      that picocli (Apache-2.0), HdrHistogram (BSD-2-Clause/CC0), Testcontainers +
      docker-java (MIT/Apache-2.0) are permissive. Note the bench jar is **not a published
      artifact**, so this is for completeness, not redistribution of the driver.
- [ ] **maven-shade-plugin** in the bench module only: main class
      `org.postgresql.client.bench.Main`, `ServicesResourceTransformer` (merge
      testcontainers/docker-java `META-INF/services`), exclude `module-info.class` and
      `META-INF/*.SF/DSA/RSA`. Bind to `package`. Confirm **no driver** is ever shaded.
- [ ] **Coverage gate**: the inherited JaCoCo `BUNDLE` check (LINE+BRANCH >= 0.20) applies
      to this module too. Plan to clear it honestly with Phase B4 unit tests; if the
      reflective/CLI-glue/Testcontainers code drags it under 0.20, add a module-local
      jacoco `<configuration>` excluding `**/ManagedPostgres*`, `**/cli/**`, `**/Main*`
      (glue that needs a live server), keeping the pure logic (metrics, durations,
      reporters, registry, script parser) covered.
- [ ] **Verify the gates**: `mvn spotless:apply` (palantir 4-space reformat of all copied
      sources); ASCII sweep (Phase B1); `mvn -o test` stays green with the new module.

### Phase B1 -- Port the driver-agnostic core (repackage `io.bench` -> `org.postgresql.client.bench`)

- [ ] `db/ConnectionFactory.java` -- verbatim logic (URLClassLoader + ServiceLoader driver
      loading; classpath fallback).
- [ ] `db/PgApi.java` -- verbatim (reflective `PGConnection` / CopyManager / getNotifications).
- [ ] `core/`: `BenchmarkContext`, `Runner`, `WorkerLoop`, `ThreadState`, `RunResult`.
- [ ] `metrics/`: `Allocation` (ThreadMXBean), `LatencyRecorder` (HdrHistogram), `Stats`.
- [ ] `output/`: `Reporter`, `TableReporter`, `JsonReporter`, `CsvReporter` (+ locale-safe
      formatting, JSON escaping -- already hardened upstream in T1.3).
- [ ] `workload/`: `Workload` SPI, `WorkloadRegistry`, `WorkloadSupport`.
- [ ] `db/`: `SchemaManager` (UNLOGGED tables + reset/vacuum), `DataLoader`, `ManagedPostgres`.
- [ ] `cli/`: `BenchCommand` (picocli), `Durations`; `Main`.
- [ ] **ASCII sweep**: replace any non-ASCII in copied Java sources (em-dashes, arrows,
      non-breaking spaces) with ASCII so it matches the project's ASCII-only policy. (Docs
      may keep prose but the plan/commit rule here is ASCII everywhere -- keep it ASCII.)
- [ ] **Spotless**: `mvn spotless:apply`; fix any palantir reflow that breaks long strings.

### Phase B2 -- Port the workloads

- [ ] Generic JDBC (`workload/impl/`): `ConnectWorkload`, `Select1Workload`,
      `SelectRowsWorkload`, `SelectByIdWorkload`, `PreparedWorkload`, `InsertWorkload`,
      `UpdateWorkload`, `ReturningWorkload`, `BatchInsertWorkload`, `TypesWorkload`,
      `StreamWorkload`, `MetadataWorkload`, `TxWorkload`, `FatTxWorkload`, `MixedWorkload`,
      `ScriptWorkload` (custom `--script` SQL with `:id/:int/:long/:double/:text` params).
- [ ] PG-specific via `PgApi` (work against pg-java-compat + pgjdbc): `CopyWorkload`,
      `CopyOutWorkload`, `ListenNotifyWorkload`.
- [ ] Register all in `WorkloadRegistry`; keep `--workload all` and comma-lists.
- [ ] Sanity-run against a live PG (Testcontainers or local) for each driver surface;
      confirm the coverage matrix in section 0 holds (native driver cleanly *skips* the
      PG-specific ones with a clear "not a PostgreSQL driver connection" error, flagged by
      the exit-code contract, rather than crashing).

### Phase B3 -- pg-java-specific enhancements (beyond a straight port)

- [ ] **Virtual-thread worker mode** `--virtual-threads` (HIGH VALUE): run workers on
      `Thread.ofVirtual()` and support a high-concurrency scenario (e.g. `--threads 10000`).
      This is exactly N5.1's "high-concurrency virtual-thread scenario" and pg-java's
      headline advantage (non-pinning, N1.7). Upstream uses only platform threads.
      Sub-tasks: thread factory switch in `Runner`; relax/rework the "one connection per
      thread" model for many-vthread runs (a bounded connection pool shared across vthreads,
      or accept N connections = N vthreads for the scenario); document the measurement.
- [ ] **`--label <name>`** run tag recorded in the report env. NEEDED because
      pg-java-compat returns the pgjdbc-identical driver name "PostgreSQL JDBC Driver"
      (N4.2), so `driver-name` alone cannot distinguish pg-java-compat from real pgjdbc in
      a matrix. Let the user stamp `pg-java-native` / `pg-java-compat` / `pgjdbc-42.7.4`.
- [ ] **pg-java classpath helper** `scripts/pg-java-classpath.sh` (or a Maven assembly):
      pg-java native needs its full runtime jar set on the bench classpath
      (protocol + core + jdbc + scram tree + slf4j-api + a binding). Provide a script that
      resolves/echoes that classpath (or builds a shaded `pg-java-all` benchmarking jar) so
      `--driver-jar` / `-cp` runs are one command.
- [ ] **Comparison runner** `scripts/run-pgjava-vs-pgjdbc.sh`: builds pg-java, fetches a
      pinned pgjdbc, and runs the suite for `pg-java-native`, `pg-java-compat`, and
      `pgjdbc` against one shared server, emitting one labelled result file per cell plus a
      combined manifest -- the raw material for the N5 comparison report.
- [ ] **ADR-0015 note in the run docs**: when both `org.postgresql.Driver`s (compat and
      real pgjdbc) are present, `DriverManager` arbitration is undefined; always benchmark
      with `--driver-jar` scoped to a single driver and/or `--driver-class` to disambiguate.
- [ ] (Optional, deferred) **Native-API workload set**: a separate profile/module that adds
      `postgresql-client` as a dep and registers native COPY / LISTEN / pull-stream workloads via
      the `Workload` SPI, to showcase the native surface. Kept OUT of the agnostic core so
      the default bench has no driver dependency.

### Phase B4 -- Tests, CI, and the committed report

- [ ] Port/extend the pure-logic unit tests (clear the coverage gate honestly):
      `ReporterLocaleTest` (locale-safe formatting, JSON escaping), plus new tests for
      `Durations.parseNanos`, `Stats` percentile/throughput math, `WorkloadRegistry.resolve`
      (names, `all`, unknown), `ScriptWorkload.parse`, and `BenchCommand.validate` argument
      matrix (mutually-exclusive `--url`/`--pg`, ranges).
- [ ] Optional IT under the `integration-tests` profile: a smoke `--pg 16 --workload
      select-1,insert,copy --count 50` run asserting exit 0 and non-empty results, so the
      bench itself is covered by CI when Docker is available. Keep it out of plain `mvn test`.
- [ ] CI wiring (rides N1.6): a manual/scheduled job that runs
      `run-pgjava-vs-pgjdbc.sh` and uploads the manifest as the N5 benchmark report.
- [ ] Commit an initial reproducible comparison report (README-referenced) to satisfy the
      N5 exit criterion once pg-java is functionally complete enough to run the suite.

### Phase B5 -- Docs and plan integration

- [ ] `postgresql-client-bench/README.md`: build, the three run modes (classpath / `--driver-jar` /
      `--pg`), the driver-surface matrix, `--label` guidance, and the pg-java-vs-pgjdbc
      comparison recipe.
- [ ] Tie into the overall plan: reference this module from **N5.1** (macro half +
      virtual-thread scenario) and **N5.6** (differential harness), and make it the vehicle
      for the **N5 exit** "committed reproducible benchmark report". Add a milestone item
      (e.g. **N5.8 `postgresql-client-bench` module**) or fold explicitly under N5.1.
- [ ] Update `docs/dependencies.md` (done in B0) and note the module in the top-level
      `README.md` module list (as build-only, not published).

## 3. How we will run it

- **Against pgjdbc**: `--driver-jar /path/postgresql-42.7.x.jar` (or on the classpath),
  URL `jdbc:postgresql://host/bench`, `--label pgjdbc-42.7.x`.
- **Against pg-java native**: `--driver-jar` with the pg-java runtime jar set (or `-cp`
  via the helper script), URL `jdbc:postgresql://host/bench`, `--label pg-java-native`.
  Generic workloads only.
- **Against pg-java compat**: `--driver-jar` the compat jar set, `--driver-class
  org.postgresql.Driver`, URL `jdbc:postgresql://host/bench`, `--label pg-java-compat`.
  All workloads incl. copy/notify.
- **Managed one-offs / CI**: `--pg 16` (Testcontainers) instead of `--url`.
- **Matrices**: `scripts/run-pgjava-vs-pgjdbc.sh` (driver axis, shared server) and the
  server-matrix wrapper; publishable numbers use `--repeat 5` and report the median, with
  a >~5% spread flagged as too-noisy.

## 4. How we will report

- Formats `table` (human), `json` (`environment` + `results[]`), `csv` (one row/workload,
  `#`-comment env). Latency in microseconds (p50/p99/max), throughput ops/sec, and
  **bytes/op** (driver allocation per op -- the key discriminator between drivers).
- Each result self-describes: JVM, sanitized URL, **`--label`**, driver name+version,
  db product+version, threads/connections, mode (duration/count), warmup, baseline RTT.
- Matrix runs accumulate a combined manifest; a small aggregation prints the pg-java vs
  pgjdbc table (ops/sec, p99, bytes/op) per workload -- the artifact behind the "faster
  than pgjdbc" claim (N5 exit).

## 5. Risks / open questions

- **Enforcer convergence** with a compile-scope Testcontainers + docker-java tree is the
  single biggest integration risk; pin transitives in `dependencyManagement` if needed.
- **Coverage gate** on an app module -- clear with logic tests or a scoped jacoco exclude.
- **Driver-name collision** (compat == "PostgreSQL JDBC Driver", N4.2) -- solved by `--label`.
- **ADR-0015** arbitration when two `org.postgresql.Driver`s coexist -- solved by scoping
  `--driver-jar` / `--driver-class`.
- **pg-java runtime classpath** assembly for native runs -- solved by the helper script /
  optional shaded `pg-java-all` bench jar.
- **JPMS exception** for a non-modular module in a modular reactor -- acceptable (leaf app),
  documented.
