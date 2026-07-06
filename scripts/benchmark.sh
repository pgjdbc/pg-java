#!/usr/bin/env bash
#
# One-shot driver benchmark: build, start the DB, run the workload suite, print results.
#
# Everything is baked in -- no knobs. Running it:
#   1. builds the reactor (bench jar + module jars + runtime classpaths),
#   2. starts the benchmark-tuned postgres container (scripts/pg-docker.sh),
#   3. runs a representative workload suite (point reads, writes, COPY, types,
#      mixed, ...) with each driver (pg-java-native, pg-java-compat, pgjdbc), plus
#      batch-insert both at its DEFAULT (no rewrite) and its BEST (rewrite on) --
#      rewrite only affects batching, so the other workloads run once,
#   4. aggregates the per-repeat CSVs into a summary table on stdout.
#
# Usage:
#   scripts/benchmark.sh
#
# Each run writes to its own results/benchmark/<timestamp>/ directory (prior runs are
# kept), with results/benchmark/latest symlinked to the most recent one.
#
# The DB container is left running so re-runs are fast; stop it with
#   scripts/pg-docker.sh down

set -euo pipefail

ROOT="$(cd "$(dirname "${0}")/.." && pwd)"

# Narration to stderr; the aggregated results table is the script's stdout output.
log() { echo "$*" >&2; }

main() {
    cd "${ROOT}"

    # sslmode=disable: a throwaway local benchmark container reached over loopback, so
    # opt out of TLS explicitly. This also silences the unauthenticated-transport warning
    # on every connection across all three cells (native/compat/pgjdbc).
    local url="jdbc:postgresql://localhost:5432/bench?sslmode=disable"
    # Each run gets its own timestamped subdirectory so previous runs are kept and can
    # be revisited; a `latest` symlink always points at the most recent one.
    local stamp
    stamp="$(date +%Y%m%d-%H%M%S)"
    local results_dir="results/benchmark/${stamp}"

    # Representative non-batch workloads: point reads, result decode, prepared,
    # single-row writes, RETURNING, type breadth, COPY in/out, and a mixed load.
    # (Rewrite flags do not affect these, so they run once.) batch-insert is run
    # separately, both without and with the rewrite.
    local survey="select-1,select-by-id,select-rows,prepared,insert,update,returning,types,copy,copy-out,mixed"

    # 1. Build the reactor once, up front, so the benchmark cells run with BUILD=0.
    log "[1/4] building the reactor..."
    mvn -q -DskipTests install
    mvn -q dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/bench-cp.txt

    # 2. Start the benchmark-tuned postgres container (idempotent).
    log "[2/4] starting the benchmark postgres container..."
    "${ROOT}/scripts/pg-docker.sh" up >/dev/null

    mkdir -p "${results_dir}"
    # Point results/benchmark/latest at this run for a stable path to the newest results.
    ln -sfn "${stamp}" "results/benchmark/latest"

    # 3a. The survey workloads, once, at default (no rewrite).
    log "[3/4] running the workload suite across native/compat/pgjdbc..."
    log "  - survey workloads (default)..."
    REWRITE=off BUILD=0 \
        URL="${url}" DB_USER=bench DB_PASSWORD=bench \
        WORKLOAD="${survey}" REPEAT=4 \
        DURATION=5s WARMUP=2s THREADS=4 ROWS=50000 \
        OUTPUT=csv RESULTS_DIR="${results_dir}" \
        "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"

    # 3b. batch-insert at default (rewrite off) and best (rewrite on). Fixed,
    #     trustworthy settings (matches benchmark run 006): batch 100, 6 repeats.
    local mode
    for mode in off on; do
        log "  - batch-insert (rewrite ${mode})..."
        REWRITE="${mode}" BUILD=0 \
            URL="${url}" DB_USER=bench DB_PASSWORD=bench \
            WORKLOAD=batch-insert BATCH_SIZE=100 REPEAT=6 \
            DURATION=8s WARMUP=3s THREADS=4 ROWS=50000 \
            OUTPUT=csv RESULTS_DIR="${results_dir}" \
            "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"
    done

    # 4. Aggregate the per-repeat CSVs into a median summary (to stdout).
    log "[4/4] results (median across repeats):"
    python3 "${ROOT}/scripts/aggregate-benchmark.py" "${results_dir}"

    log ""
    log "raw CSVs in ${results_dir}/ (also results/benchmark/latest) ; prior runs kept alongside it."
    log "DB still up (scripts/pg-docker.sh down to stop it)."
}

main "$@"
