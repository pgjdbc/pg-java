#!/usr/bin/env bash
#
# One-shot driver benchmark: build, start the DB, run the batch-insert suite, print results.
#
# Everything is baked in -- no knobs. Running it:
#   1. builds the reactor (bench jar + module jars + runtime classpaths),
#   2. starts the benchmark-tuned postgres container (scripts/pg-docker.sh),
#   3. runs batch-insert with each driver (pg-java-native, pg-java-compat, pgjdbc)
#      at its DEFAULT (no batch rewrite) and its BEST (batch rewrite on),
#   4. aggregates the per-repeat CSVs into a summary table on stdout.
#
# Usage:
#   scripts/benchmark.sh
#
# The DB container is left running so re-runs are fast; stop it with
#   scripts/pg-docker.sh down

set -euo pipefail

ROOT="$(cd "$(dirname "${0}")/.." && pwd)"

# Narration to stderr; the aggregated results table is the script's stdout output.
log() { echo "$*" >&2; }

main() {
    cd "${ROOT}"

    local url="jdbc:postgresql://localhost:5432/bench"
    local results_dir="results/benchmark"

    # 1. Build the reactor once, up front, so the benchmark cells run with BUILD=0.
    log "[1/4] building the reactor..."
    mvn -q -DskipTests install
    mvn -q dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/bench-cp.txt

    # 2. Start the benchmark-tuned postgres container (idempotent).
    log "[2/4] starting the benchmark postgres container..."
    "${ROOT}/scripts/pg-docker.sh" up >/dev/null

    # 3. Run batch-insert: each driver at default (rewrite off) and best (rewrite on).
    #    Fixed, trustworthy settings (matches benchmark run 006): batch 100, 6 repeats.
    log "[3/4] running batch-insert (default vs best) across native/compat/pgjdbc..."
    rm -rf "${results_dir}"
    mkdir -p "${results_dir}"
    local mode
    for mode in off on; do
        REWRITE="${mode}" BUILD=0 \
            URL="${url}" DB_USER=bench DB_PASSWORD=bench \
            WORKLOAD=batch-insert BATCH_SIZE=100 REPEAT=6 \
            DURATION=8s WARMUP=3s THREADS=4 ROWS=50000 \
            OUTPUT=csv RESULTS_DIR="${results_dir}" \
            "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"
    done

    # 4. Aggregate the per-repeat CSVs into a median summary (to stdout).
    log "[4/4] results (median ops/sec across repeats):"
    python3 "${ROOT}/scripts/aggregate-sweep.py" "${results_dir}"

    log ""
    log "raw CSVs in ${results_dir}/ ; DB still up (scripts/pg-docker.sh down to stop it)."
}

main "$@"
