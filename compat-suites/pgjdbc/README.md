# pgjdbc compat suite

Run pgjdbc's own end-to-end test suite -- unmodified, from an arbitrary pgjdbc
git ref -- against our `pg-java-pgjdbc-compat` driver, and produce one
categorized report of what passed, failed, was skipped, or could not run.

No pgjdbc source is copied into this repo, and nothing in the pgjdbc checkout is
patched: the driver swap, the slimmed test-support, and the exclusions are all
injected at run time via a Gradle init script. See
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
   surface (JDBC metadata, parameter statuses, manual escaping), dropping the
   handful of helpers whose callers are excluded anyway. The bulk is copied
   verbatim, so it tracks upstream drift; patches apply strictly and fail loudly
   if an anchor moved.
6. **Compile + exclude loop** (`harness.init.gradle.kts` + `parse-compile-errors.py`):
   the init script swaps the uber-jar in for pgjdbc's `:pgjdbc` (Gradle
   `:postgresql`) main output, points `:testkit` at the slimmed support, and
   applies the exclude list. Any file the compiler still rejects is added to the
   exclude set and the compile is retried until it builds clean.
7. **Provision Postgres** by reusing pgjdbc's own `docker/postgres-server` compose
   stack (or `--external-db` to target a running server).
8. **Preflight** the database by opening one real connection with the compat driver
   (`Preflight.java`, a standalone one-shot program) and running `SELECT 1`. A down
   or misconfigured server fails the harness here, fast and unambiguously, instead
   of turning every test into a connection error that reads as a compat regression.
9. **Run** `:postgresql:test` under the init script (with `--continue`, so a test
   failure is report signal, not a hard stop).
10. **Aggregate** (`report.py`) into `report.json` and a printed summary.
11. **Gate** (`gate.py`) against a committed baseline; nonzero exit on regression.

## Reading the report

`target/pgjdbc-suite/report.json` (and the printed summary) has four buckets:

| bucket                | meaning                                                        |
| --------------------- | -------------------------------------------------------------- |
| **passed**            | ran and passed -- compat honored the behavior                  |
| **failed**            | ran and failed -- **a real compat gap**, the signal to chase   |
| **skipped**           | ran but assumption-skipped -- server version/feature absent    |
| **excluded (internal)** | never compiled against compat -- annotated with the offending symbol or compiler reason (`static-scan` vs `compile-loop` stage) |

It is stamped with the resolved pgjdbc SHA, the PG version, and the compat jar
version.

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
| `run.sh`                    | orchestrator (steps 1-11)                                |
| `extract-symbols.py`        | T3: symbols the compat uber-jar provides                 |
| `classify.py`               | T4/T4a: static portable-vs-internal classifier + floor   |
| `slim-support.py`           | T5a: derive the slimmed, neutralized test-support        |
| `harness.init.gradle.kts`   | T5: Gradle init script (driver + support swap, excludes) |
| `parse-compile-errors.py`   | T6: turn compile errors into the next exclusions         |
| `Preflight.java`            | one-shot driver connect used as the pre-run DB check     |
| `report.py`                 | T10: the four-bucket report                              |
| `gate.py`                   | T11: baseline diff + CI gate                             |
| `baselines/<ref>.json`      | committed expectation per ref                            |
| `Dockerfile`                | T12: the ephemeral runner image                          |
| `run-in-container.sh`       | T12: run the whole flow in a throwaway container         |
