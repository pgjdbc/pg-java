# pgjdbc compat suite

Run pgjdbc's own end-to-end test suite -- unmodified, from an arbitrary pgjdbc
git ref -- against our `postgresql-client-pgjdbc-compat` driver, and produce one
categorized report of what passed, failed, was skipped, or could not run.

The pgjdbc tree is not vendored and nothing in the pgjdbc checkout is patched:
the driver swap, the slimmed test-support, and the exclusions are all injected
at run time via a Gradle init script. (`slim-support.py` does embed short
excerpts of pgjdbc's test-support sources as its replacement anchors; pgjdbc is
BSD 2-Clause, copyright the PostgreSQL Global Development Group.) See
[`docs/plans/test-vs-pgjdbc.md`](../../docs/plans/test-vs-pgjdbc.md) for the full
design and rationale.

## Quick start

```bash
# Against a throwaway Postgres the harness provisions from pgjdbc's own compose stack:
compat-suites/pgjdbc/run.sh REL42.7.13 --pg 16

# Against an already-running server (db/user/pass all "test" on localhost:5432):
compat-suites/pgjdbc/run.sh REL42.7.13 --external-db

# Provide a prebuilt uber-jar instead of building one:
compat-suites/pgjdbc/run.sh REL42.7.13 --uber-jar path/to/postgresql-<ver>-uber.jar
```

The first argument is any pgjdbc ref -- a branch, tag, or commit hash.

### In a throwaway container

`run-in-container.sh` runs the whole flow in an ephemeral container, so the only
inputs are the ref and the uber-jar (built here if omitted). The runner image
carries the JDK, git, python, and the Docker CLI; the harness scripts; and it
reuses pgjdbc's own compose stack for the database via the mounted host Docker
socket.

```bash
# Builds the runner image, provisions Postgres, runs, and reports -- all throwaway:
compat-suites/pgjdbc/run-in-container.sh REL42.7.13 --pg 16

# Extra options pass straight through to run.sh:
compat-suites/pgjdbc/run-in-container.sh REL42.7.13 --uber-jar /path/to/uber.jar --update-baseline
```

The work dir is mounted at an identical path inside and outside the container so
pgjdbc's compose bind-mounts (resolved by the host daemon) point at real host
paths, and the run shares the host network to reach the provisioned server.
Provisioning publishes Postgres on host port 5432, so stop any server already
bound there first -- or target an existing one with `--external-db --pg-host <host>`.

### Requirements

- JDK 17+ and `python3` on the host (the pgjdbc build uses its own `./gradlew`).
- Docker, only if you let the harness provision the database (omit with
  `--external-db`).
- Network access the first time: the pgjdbc checkout, Gradle wrapper, and pgjdbc's
  build plugins are downloaded.

## How it works

The harness is a pipeline; each step writes artifacts under
`target/pgjdbc-suite/` so a run is reproducible and diffable.

1. **Resolve the compat uber-jar** (`--uber-jar`, else build it via the
   `compat-uber` Maven profile). The uber-jar owns the `org.postgresql.*`
   namespace -- it *is* the driver under test.
2. **Clone pgjdbc** at the ref into the work dir.
3. **Extract provided symbols** (`extract-symbols.py`): every `org.postgresql.*`
   type the uber-jar ships.
4. **Classify test files** (`classify.py`): a static import scan splits the test
   files into portable (compile against compat) vs internal (reference a
   non-shipped `org.postgresql` type). Records the offending symbol per file.
   - **T4a**: the shared test-support root is autodetected (`testkit/src/main/java`
     on >= 42.7.13, else `pgjdbc/src/testFixtures/java`); its non-shipped types are
     the *floor* -- until they resolve, nothing compiles.
5. **Slim the test-support** (`slim-support.py`): copy the checkout's shared
   support and neutralize only its internal-referencing methods to the public
   surface (JDBC metadata, parameter statuses, manual escaping). Types compat
   ships (`ServerVersion`, `Version`, `Oid`, `PreferQueryMode`) stay untouched,
   so the `Version`-typed helpers (`haveMinimumServerVersion`,
   `assumeMinimumServerVersion`) and the `preferQueryMode` plumbing survive for
   their many callers. A short list of self-contained internal utilities (`GT`,
   `ResourceLock`, `URLCoder`, `ClassUtils`, ...) is copied in as test-support
   source -- never shipped -- and the classifier counts them as available. The
   bulk is copied verbatim, so it tracks upstream drift; patches apply strictly
   and fail loudly if an anchor moved.
6. **Patch the curated test files** (`patch-tests.py`): a few high-value files
   (StatementTest, PreparedStatementTest, ConnectionTest, CopyTest,
   TimestampTest, GetObjectTest, XADataSourceTest, ...) reach pgjdbc internals
   from only a handful of their methods. Each is copied into a work-dir overlay
   with just those members stripped (imports and whole methods dropped by name,
   strict anchors, loud failure on upstream drift); the init script compiles the
   overlay copy instead of the original. The report annotates each patched file
   with "ran N of M test methods" so partial coverage is never mistaken for
   full coverage. The overlay also injects the harness-OWNED sources under
   `harness-tests/` -- see the driver-identity guard below.
7. **Compile + exclude loop** (`harness.init.gradle.kts` + `parse-compile-errors.py`):
   the init script swaps the uber-jar in for pgjdbc's `:pgjdbc` (Gradle
   `:postgresql`) main output, points `:testkit` at the slimmed support, lays
   the patched-test overlay over the originals, and applies the exclude list.
   Any file the compiler still rejects is added to the exclude set and the
   compile is retried until it builds clean.
8. **Provision Postgres** by reusing pgjdbc's own `docker/postgres-server` compose
   stack (or `--external-db` to target a running server). With a non-default
   `--pg-port` (say 5432 is already taken), the harness derives a port-shifted
   sibling compose file in the checkout's compose dir; the checkout's own files
   stay unpatched.
9. **Preflight** the database by opening one real connection with the compat driver
   (`Preflight.java`, a standalone one-shot program) and running `SELECT 1`. A down
   or misconfigured server fails the harness here, fast and unambiguously, instead
   of turning every test into a connection error that reads as a compat regression.
10. **Run** `:postgresql:test` under the init script (with `--continue`, so a test
   failure is report signal, not a hard stop).
11. **Aggregate** (`report.py`) into `report.json` and a printed summary, including
   a ranked **top blockers** table (missing symbol or compiler reason -> number of
   excluded files) so the next highest-leverage compat gap is obvious from the
   report alone.
12. **Gate** (`gate.py`) against a committed baseline; nonzero exit on regression.

## The driver-identity guard

The whole suite is meaningless if it silently runs against a real pgjdbc
instead of the compat driver (say the classpath swap regressed), so the harness
proves the driver's identity twice per run:

- **Statically**, in the init script: before the test task starts, every test
  runtime classpath entry is scanned for `org/postgresql/Driver.class`; exactly
  one may provide it, and it must be the compat uber-jar, or the build fails.
- **At run time**, from inside the suite's own JVM:
  `harness-tests/org/postgresql/test/harness/CompatDriverIdentityTest.java`
  (injected through the overlay) asserts that `DriverManager` resolves
  `jdbc:postgresql:` to a Driver whose code source is the uber-jar, that the
  shaded pg-java core loads from the same jar and a live `TestUtil.openDB()`
  connection unwraps to it (impossible on real pgjdbc), and that a class every
  real pgjdbc binary ships (`org.postgresql.core.v3.QueryExecutorImpl`) is
  absent. It runs -- and must pass -- as part of every suite run, so the
  baseline itself carries the proof.

## Reading the report

`target/pgjdbc-suite/report.json` (and the printed summary) has four buckets:

| bucket                | meaning                                                        |
| --------------------- | -------------------------------------------------------------- |
| **passed**            | ran and passed -- compat honored the behavior                  |
| **failed**            | ran and failed -- **a real compat gap**, the signal to chase   |
| **skipped**           | ran but assumption-skipped -- server version/feature absent    |
| **excluded (internal)** | never compiled against compat -- annotated with the offending symbol or compiler reason (`static-scan` vs `compile-loop` stage) |

Two annotations qualify the buckets:

- **patched**: a curated file that ran from the overlay with some members
  stripped, annotated "ran N of M test methods" plus the exact dropped members.
- **top_blockers**: the ranked count of excluded files per missing symbol or
  compiler reason -- the data a coverage-improvement round starts from.

It is stamped with the resolved pgjdbc SHA, the PG version, and the compat jar
version.

## What-if analysis

Before shipping a new compat type, quantify its static rescue set without
writing any code: put the candidate FQNs in a file and run

```bash
python3 compat-suites/pgjdbc/classify.py \
    --symbols target/pgjdbc-suite/provided-symbols.txt \
    --assume-symbols candidates.txt \
    --root target/pgjdbc-suite/pgjdbc/pgjdbc/src/test/java \
    --fixtures-root target/pgjdbc-suite/pgjdbc/testkit/src/main/java \
    --provided-source-root target/pgjdbc-suite/slim-support \
    --out-dir /tmp/what-if
```

It lists the currently-excluded files that would become statically portable.
(The normal outputs are unaffected; the what-if result goes to stderr and an
`assume` block in `classification.json`.)

## Baseline and CI gate

The gate compares a run against `baselines/<ref>.json`:

```bash
# Fail CI on any regression (new failure or a file that used to run now excluded):
compat-suites/pgjdbc/run.sh REL42.7.13 --external-db          # exit 1 on regression

# Accept the current results as the new expectation:
compat-suites/pgjdbc/run.sh REL42.7.13 --external-db --update-baseline
```

An *improvement* (a previously-failing test now passing, or a previously-excluded
file now running) never fails the gate -- it prints a nudge to refresh the
baseline so the win is locked in.

## Options

Run `run.sh` with no arguments for the full list. The common ones:

- `--pg VERSION` -- target Postgres version/image (default `16`).
- `--uber-jar PATH` -- use a prebuilt compat uber-jar instead of building one.
- `--external-db` / `--pg-host` / `--pg-port` -- target a running server.
- `--skip-run` -- stop once the test set compiles (no DB, no run) -- fast way to
  check the compile floor for a new ref.
- `--skip-preflight` -- skip the pre-run database connectivity check (for example a
  non-default database name).
- `--baseline PATH` / `--update-baseline` -- gate control.
- `--work-dir DIR` -- scratch dir (default `target/pgjdbc-suite`).

## Files

| file                        | role                                                     |
| --------------------------- | -------------------------------------------------------- |
| `run.sh`                    | orchestrator (steps 1-12)                                |
| `extract-symbols.py`        | T3: symbols the compat uber-jar provides                 |
| `classify.py`               | T4/T4a: static portable-vs-internal classifier + floor (+ `--assume-symbols` what-if) |
| `slim-support.py`           | T5a: derive the slimmed, neutralized test-support        |
| `patch-tests.py`            | curated test-file overlay (strip internal-only members)  |
| `harness.init.gradle.kts`   | T5: Gradle init script (driver + support swap, overlay, excludes) |
| `parse-compile-errors.py`   | T6: turn compile errors into the next exclusions         |
| `Preflight.java`            | one-shot driver connect used as the pre-run DB check     |
| `report.py`                 | T10: the report (buckets, patched files, top blockers)   |
| `gate.py`                   | T11: baseline diff + CI gate                             |
| `baselines/<ref>.json`      | committed expectation per ref                            |
| `Dockerfile`                | T12: the ephemeral runner image                          |
| `run-in-container.sh`       | T12: run the whole flow in a throwaway container         |
