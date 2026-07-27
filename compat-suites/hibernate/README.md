# Hibernate compat suite

Run Hibernate ORM's own integration test suite -- unmodified, from an arbitrary
Hibernate git ref -- against our `postgresql-client-pgjdbc-compat` driver, and produce one
categorized report of what passed, failed, was skipped, or is known-incompatible.

No Hibernate source is copied into this repo, and nothing in the Hibernate
checkout is patched: the driver swap is injected at run time via a Gradle init
script. See [`docs/plans/test-vs-hibernate.md`](../../docs/plans/test-vs-hibernate.md)
for the full design and rationale.

This is the simplest of the compat suites. Hibernate's tests are written against
Hibernate's own API, not `org.postgresql` internals, so there is no compile-time
exclusion problem -- it is a pure runtime driver swap. Failures map directly to
application-visible compat gaps.

## Quick start

```bash
# Against a throwaway Postgres the harness provisions:
compat-suites/hibernate/run.sh 6.6.4.Final --pg 16

# Against an already-running server that already has the hibernate_orm_test
# db/user/pass (all "hibernate_orm_test") on localhost:5432:
compat-suites/hibernate/run.sh 6.6.4.Final --external-db

# Provide a prebuilt uber-jar instead of building one:
compat-suites/hibernate/run.sh 6.6.4.Final --uber-jar path/to/postgresql-<ver>-uber.jar
```

The first argument is any Hibernate ORM ref -- a branch, tag, or commit hash.

### In a throwaway container

`run-in-container.sh` runs the whole flow in an ephemeral container, so the only
inputs are the ref and the uber-jar (built here if omitted). The runner image
carries the JDK, git, python, and the Docker CLI; the harness scripts; and it
provisions the database as a plain `postgres` container via the mounted host
Docker socket.

```bash
compat-suites/hibernate/run-in-container.sh 6.6.4.Final --pg 16
compat-suites/hibernate/run-in-container.sh main --uber-jar /path/to/uber.jar --update-baseline
```

Provisioning publishes Postgres on host port 5432 by default; pass `--pg-port` to
use another one when that port is taken, or target an existing server with
`--external-db --pg-host <host>`. A non-default endpoint is passed to the build as
Hibernate's own `-DdbHost=host:port`, which is interpolated into the profile's JDBC
url before it is substituted into `hibernate.properties` -- the test JVM reads its
connection coordinates off the classpath, so a `-Djdbc.url` would be ignored.

### Requirements

- JDK 21+ and `python3` on the host (the Hibernate build uses its own `./gradlew`).
- Docker, only if you let the harness provision the database (omit with
  `--external-db`).
- Network access the first time: the Hibernate checkout, its Gradle wrapper, and
  its build plugins are downloaded.

## How it works

The harness is a short pipeline; each step writes artifacts under
`target/hibernate-suite/` so a run is reproducible and diffable.

1. **Resolve the compat uber-jar** (`--uber-jar`, else build it via the
   `compat-uber` Maven profile using the repo's `./mvnw`). The uber-jar owns the
   `org.postgresql.*` namespace -- it *is* the driver under test.
2. **Clone Hibernate** at the ref into the work dir.
3. **Publish the GAV shadow** (`publish-shadow.py`): lay the uber-jar into a local
   Maven repo under `org.postgresql:postgresql:<version>`, with a generated POM
   that declares the `slf4j-api` the uber-jar leaves as provided. Presenting our
   driver under the real coordinates keeps Hibernate's dialect auto-detection
   honest.
4. **Provision Postgres** as a plain container whose db/user/pass all match the
   stock `pgsql` profile (`hibernate_orm_test`), or `--external-db` to target a
   running server.
5. **Preflight** the database by opening one real connection with the compat driver
   (`Preflight.java`) and running `SELECT 1`. A down or misconfigured server fails
   the harness here, fast, instead of turning every test into a connection error
   that reads as a compat regression.
6. **Run** Hibernate's `:hibernate-core:test` (overridable with `--gradle-task`)
   under the init script with `-Pdb=pgsql` and `--continue`, so a test failure is
   report signal, not a hard stop. The init script (`harness.init.gradle.kts`)
   substitutes `org.postgresql:postgresql` for our shadowed jar and, if the DB is
   not on the profile's default endpoint, forces the JDBC url/user/pass onto the
   test tasks.
7. **Aggregate** (`report.py`) into `report.json` and a printed summary, applying
   the deny-list.
8. **Gate** (`gate.py`) against a committed baseline; nonzero exit on regression.

## Reading the report

`target/hibernate-suite/report.json` (and the printed summary) has four buckets:

| bucket                 | meaning                                                        |
| ---------------------- | -------------------------------------------------------------- |
| **passed**             | ran and passed -- compat honored the behavior                  |
| **failed**             | ran and failed -- **a real compat gap**, the signal to chase   |
| **skipped**            | ran but assumption-skipped -- server version/feature absent    |
| **known-incompatible** | ran and failed, but matches the curated deny-list (a documented pgjdbc-specific quirk we do not reproduce), annotated with the reason |

There is no "excluded (internal)" bucket -- unlike the pgjdbc suite there is no
compile-time exclusion. The report is stamped with the resolved Hibernate SHA, the
PG version, and the compat jar version. A deny-listed test that now passes is
flagged as `stale_deny_list` so the entry can be pruned.

## Deny-list

`deny-list.txt` is the curated set of known-incompatible tests. Each entry is a
pattern (matched against a testcase's `classname` or `classname.name`, shell globs
allowed) plus a required reason. During aggregation a *failing* test that matches
moves from `failed` to `known-incompatible`; it does not read as a real gap and
does not trip the gate. Prefer fixing the driver over adding an entry -- every one
is a documented, revisitable compat decision.

## Baseline and CI gate

The gate compares a run against `baselines/<ref>.json`:

```bash
# Fail CI on any regression (a new failure, or a test newly known-incompatible):
compat-suites/hibernate/run.sh 6.6.4.Final --external-db          # exit 1 on regression

# Accept the current results as the new expectation:
compat-suites/hibernate/run.sh 6.6.4.Final --external-db --update-baseline
```

An *improvement* (a previously-failing test now passing) never fails the gate --
it prints a nudge to refresh the baseline so the win is locked in. See
[`baselines/README.md`](baselines/README.md).

Tests are matched without their parameter index: JUnit renders a parameterized
case as `[7] LOAD, lazyOneToOneOwned`, and Hibernate does not number those
stably, so the same failing cases return under permuted indices from one run to
the next. Comparing on the index would report an equal number of regressions and
fixes on every run. Cases whose text is identical once the index is dropped are
compared by count, so a class that really does gain or lose one still shows up.

## Options

Run `run.sh` with no arguments for the full list. The common ones:

- `--pg VERSION` -- target Postgres version/image (default `16`).
- `--gradle-task TASK` -- Hibernate test task (default `:hibernate-core:test`).
- `--uber-jar PATH` -- use a prebuilt compat uber-jar instead of building one.
- `--external-db` / `--pg-host` / `--pg-port` -- target a running server.
- `--skip-run` -- stop once the GAV shadow is published (no DB, no run) -- fast way
  to check the build/publish path for a new ref.
- `--skip-preflight` -- skip the pre-run database connectivity check.
- `--baseline PATH` / `--update-baseline` -- gate control.
- `--work-dir DIR` -- scratch dir (default `target/hibernate-suite`).

## Files

| file                        | role                                                     |
| --------------------------- | -------------------------------------------------------- |
| `run.sh`                    | orchestrator (steps 1-8)                                 |
| `publish-shadow.py`         | H2: publish the uber-jar as `org.postgresql:postgresql`  |
| `harness.init.gradle.kts`   | H3: Gradle init script (GAV substitution + endpoint)     |
| `Preflight.java`            | one-shot driver connect used as the pre-run DB check     |
| `deny-list.txt`             | H6: curated known-incompatible tests, with reasons       |
| `report.py`                 | H7: the four-bucket report                               |
| `gate.py`                   | H8: baseline diff + CI gate                              |
| `baselines/<ref>.json`      | committed expectation per ref                            |
| `Dockerfile`                | H9: the ephemeral runner image                           |
| `run-in-container.sh`       | H9: run the whole flow in a throwaway container          |
