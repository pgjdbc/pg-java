#!/usr/bin/env bash
#
# One-shot driver benchmark: build, start the DB, run the workload suite, print results.
#
# Sensible defaults are baked in, but every knob can be overridden from the
# environment. Running it:
#   1. builds the reactor (bench jar + module jars + runtime classpaths),
#   2. recreates a fresh benchmark-tuned postgres container (scripts/pg-docker.sh),
#      destroying any container left over from a prior run so the DB starts clean,
#   3. runs a representative workload suite (point reads, writes, COPY, types,
#      mixed, ...) with each driver (pg-java-native, pg-java-compat, pgjdbc), plus
#      batch-insert swept over the rewrite modes: DEFAULT (no rewrite), rewrite ON
#      (pgjdbc-style: native arrays, compat/pgjdbc multi-row VALUES), and ARRAYS
#      (the compat driver with the native array rewrite passed through) --
#      rewrite only affects batching, so the other workloads run once, plus the
#      native-only pipeline workloads (ADR-0019): pipeline-insert and pipeline-bulk
#      at the same sizing as batch-insert (apples-to-apples over the three insert
#      APIs), pipeline-select (vs select-by-id) and pipeline-mixed. These skip on
#      compat/pgjdbc, which have no pipelining API,
#   4. aggregates the per-repeat CSVs into a summary table on stdout.
#
# Usage:
#   scripts/benchmark.sh
#   DURATION=10s scripts/benchmark.sh          # override one knob, keep the rest
#   THREADS=8 ROWS=100000 scripts/benchmark.sh
#
# Environment (all optional; defaults in parentheses):
#   URL          JDBC URL of the benchmark DB
#                (jdbc:postgresql://localhost:5432/bench?sslmode=disable)
#   DB_USER      database user     (bench)
#   DB_PASSWORD  database password (bench)
#   THREADS      worker threads, both phases (4)
#   ROWS         dataset size, both phases   (50000)
#
#   The survey and batch-insert phases historically ran with different
#   repeat/duration/warmup values, so each keeps its own default. Setting the
#   plain variable overrides BOTH phases; the SURVEY_*/BATCH_* variants override
#   just one phase and win over the plain override.
#     REPEAT   / SURVEY_REPEAT   (4)  / BATCH_REPEAT   (6)
#     DURATION / SURVEY_DURATION (5s) / BATCH_DURATION (8s)
#     WARMUP   / SURVEY_WARMUP   (2s) / BATCH_WARMUP   (3s)
#
#   WORKLOAD       survey workload selection
#                  (select-1,select-by-id,select-rows,wide-row,null-heavy,
#                   prepared,insert,update,returning,types,copy,copy-out,mixed)
#   BATCH_SIZE     rows per batched iteration, batch phase (100)
#   BATCH_REWRITES rewrite modes swept in the batch phase  (off on arrays)
#                  off/on run all three drivers; arrays runs only the compat cell
#                  with pg-java's array rewrite (rewriteBatchUsingArrays=on)
#   PIPELINE_WORKLOAD native-only pipeline workloads run in the pipeline phase
#                  (pipeline-insert,pipeline-bulk,pipeline-select,pipeline-mixed).
#                  Run once at the batch-phase sizing (BATCH_SIZE/BATCH_REPEAT/...)
#                  so pipeline-insert lines up with batch-insert; set empty to skip.
#
#   PGJDBC_JAR / PGJDBC_VERSION are passed through to the underlying runner
#   (scripts/run-pgjava-vs-pgjdbc.sh) to control the real-pgjdbc comparison cell.
#
# Each run writes to its own results/benchmark/<timestamp>/ directory (prior runs are
# kept), with results/benchmark/latest symlinked to the most recent one.
#
# The DB container is destroyed and recreated at the start of every run, and torn
# down again when the run finishes (including on failure), so each run -- and each
# driver cell within it -- starts against a fresh database.

set -euo pipefail

ROOT="$(cd "$(dirname "${0}")/.." && pwd)"

# --- Tunable knobs (defaults preserved; override any via the environment) -----
# sslmode=disable: a throwaway local benchmark container reached over loopback, so
# opt out of TLS explicitly. This also silences the unauthenticated-transport warning
# on every connection across all three cells (native/compat/pgjdbc).
URL="${URL:-jdbc:postgresql://localhost:5432/bench?sslmode=disable}"
DB_USER="${DB_USER:-bench}"
DB_PASSWORD="${DB_PASSWORD:-bench}"

# Shared across both phases.
THREADS="${THREADS:-4}"
ROWS="${ROWS:-50000}"

# Survey phase. Each knob falls back to the shared plain override (REPEAT/DURATION/
# WARMUP) when its SURVEY_* form is unset, and to the historical default otherwise.
SURVEY_REPEAT="${SURVEY_REPEAT:-${REPEAT:-4}}"
SURVEY_DURATION="${SURVEY_DURATION:-${DURATION:-5s}}"
SURVEY_WARMUP="${SURVEY_WARMUP:-${WARMUP:-2s}}"
# Representative non-batch workloads: point reads, result decode, prepared,
# single-row writes, RETURNING, type breadth, COPY in/out, and a mixed load.
# (Rewrite flags do not affect these, so they run once.)
SURVEY_WORKLOAD="${WORKLOAD:-select-1,select-by-id,select-rows,wide-row,null-heavy,prepared,insert,update,returning,types,copy,copy-out,mixed}"

# batch-insert phase. Fixed, trustworthy settings (matches benchmark run 006):
# batch 100, 6 repeats, swept with rewrite off, on (pgjdbc-style per driver), and
# arrays (the compat driver with the native array rewrite passed through).
BATCH_REPEAT="${BATCH_REPEAT:-${REPEAT:-6}}"
BATCH_DURATION="${BATCH_DURATION:-${DURATION:-8s}}"
BATCH_WARMUP="${BATCH_WARMUP:-${WARMUP:-3s}}"
BATCH_SIZE="${BATCH_SIZE:-100}"
BATCH_REWRITES="${BATCH_REWRITES:-off on arrays}"

# Native-only pipeline phase (ADR-0019). Runs at the batch-phase sizing so
# pipeline-insert is directly comparable to batch-insert (same rows, same commit
# cadence); pipeline-bulk is the third insert leg, pipeline-select pairs with
# select-by-id, and pipeline-mixed is the heterogeneous section. compat/pgjdbc
# have no pipelining API, so those cells skip. Set empty to skip the phase.
PIPELINE_WORKLOAD="${PIPELINE_WORKLOAD:-pipeline-insert,pipeline-bulk,pipeline-select,pipeline-mixed}"

# Narration to stderr; the aggregated results table is the script's stdout output.
log() { echo "$*" >&2; }

main() {
    cd "${ROOT}"

    # Each run gets its own timestamped subdirectory so previous runs are kept and can
    # be revisited; a `latest` symlink always points at the most recent one.
    local stamp
    stamp="$(date +%Y%m%d-%H%M%S)"
    local results_dir="results/benchmark/${stamp}"

    # 1. Build the reactor once, up front, so the benchmark cells run with BUILD=0.
    log "[1/4] building the reactor..."
    "${ROOT}/mvnw" -q -DskipTests install
    "${ROOT}/mvnw" -q dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/bench-cp.txt

    # 2. Recreate the benchmark-tuned postgres container from scratch so the run
    # starts against a clean database (no schema or rows left by a prior run).
    # An EXIT trap tears it down again when the run finishes -- on success or
    # failure -- so nothing is left behind.
    log "[2/4] recreating the benchmark postgres container (fresh)..."
    trap 'log "tearing down the benchmark postgres container..."; "${ROOT}/scripts/pg-docker.sh" down >/dev/null 2>&1 || true' EXIT
    "${ROOT}/scripts/pg-docker.sh" down >/dev/null 2>&1 || true
    "${ROOT}/scripts/pg-docker.sh" up >/dev/null

    mkdir -p "${results_dir}"
    # Point results/benchmark/latest at this run for a stable path to the newest results.
    ln -sfn "${stamp}" "results/benchmark/latest"

    # 3a. The survey workloads, once, at default (no rewrite).
    log "[3/4] running the workload suite across native/compat/pgjdbc..."
    log "  - survey workloads (default)..."
    REWRITE=off BUILD=0 \
        URL="${URL}" DB_USER="${DB_USER}" DB_PASSWORD="${DB_PASSWORD}" \
        WORKLOAD="${SURVEY_WORKLOAD}" REPEAT="${SURVEY_REPEAT}" \
        DURATION="${SURVEY_DURATION}" WARMUP="${SURVEY_WARMUP}" \
        THREADS="${THREADS}" ROWS="${ROWS}" \
        OUTPUT=csv RESULTS_DIR="${results_dir}" \
        "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"

    # 3b. batch-insert, swept over the rewrite modes (off, on, arrays; the arrays
    # mode runs only the compat cell -- see run-pgjava-vs-pgjdbc.sh).
    local mode
    for mode in ${BATCH_REWRITES}; do
        log "  - batch-insert (rewrite ${mode})..."
        REWRITE="${mode}" BUILD=0 \
            URL="${URL}" DB_USER="${DB_USER}" DB_PASSWORD="${DB_PASSWORD}" \
            WORKLOAD=batch-insert BATCH_SIZE="${BATCH_SIZE}" REPEAT="${BATCH_REPEAT}" \
            DURATION="${BATCH_DURATION}" WARMUP="${BATCH_WARMUP}" \
            THREADS="${THREADS}" ROWS="${ROWS}" \
            OUTPUT=csv RESULTS_DIR="${results_dir}" \
            "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"
    done

    # 3c. The native-only pipeline workloads (ADR-0019), once at the batch-phase
    # sizing (rewrite does not apply, so REWRITE=off). Native runs them; the
    # compat/pgjdbc cells skip (no pipelining API). Skipped when PIPELINE_WORKLOAD
    # is empty.
    if [ -n "${PIPELINE_WORKLOAD}" ]; then
        log "  - pipeline workloads (${PIPELINE_WORKLOAD})..."
        REWRITE=off BUILD=0 \
            URL="${URL}" DB_USER="${DB_USER}" DB_PASSWORD="${DB_PASSWORD}" \
            WORKLOAD="${PIPELINE_WORKLOAD}" BATCH_SIZE="${BATCH_SIZE}" REPEAT="${BATCH_REPEAT}" \
            DURATION="${BATCH_DURATION}" WARMUP="${BATCH_WARMUP}" \
            THREADS="${THREADS}" ROWS="${ROWS}" \
            OUTPUT=csv RESULTS_DIR="${results_dir}" \
            "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"
    fi

    # 4. Aggregate the per-repeat CSVs into a median summary (to stdout).
    log "[4/4] results (median across repeats):"
    python3 "${ROOT}/scripts/aggregate-benchmark.py" "${results_dir}"

    log ""
    log "raw CSVs in ${results_dir}/ (also results/benchmark/latest) ; prior runs kept alongside it."
    log "DB container will be torn down on exit (recreated fresh on the next run)."
}

main "$@"
