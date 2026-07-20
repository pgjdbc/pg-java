#!/usr/bin/env bash
#
# Sweeps batch-insert across a range of batch sizes, with batch-rewrite both OFF
# and ON, for all three driver surfaces (pg-java-native, pg-java-compat, pgjdbc)
# on one shared server. Builds the reactor ONCE and reuses it for every cell
# (each cell is a fresh JVM via run-pgjava-vs-pgjdbc.sh with BUILD=0), so the
# whole sweep pays a single Maven build.
#
# Every cell runs --repeat measured phases so the report can aggregate across
# repeats (median throughput) instead of trusting a single noisy phase.
#
# Usage:
#   URL='jdbc:postgresql://localhost:5432/bench' scripts/run-batch-sweep.sh
#
# Environment (in addition to everything run-pgjava-vs-pgjdbc.sh honors):
#   BATCH_SIZES  space-separated batch sizes to sweep (default: "1 10 100 500 1000")
#   REWRITES     space-separated rewrite modes to sweep (default: "off on";
#                "arrays" is also accepted: the compat cell only, with pg-java's
#                array rewrite -- see run-pgjava-vs-pgjdbc.sh)
#   DURATION     measured length per repeat (default: 10s)
#   WARMUP       warmup length per cell     (default: 3s)
#   REPEAT       measured repeats per cell  (default: 3)
#   THREADS      worker threads             (default: 4)
#   ROWS         dataset size               (default: 50000)
#   WORKLOAD     workload                   (default: batch-insert)

set -euo pipefail

URL="${URL:?set URL to a JDBC URL, e.g. jdbc:postgresql://localhost:5432/bench}"
BATCH_SIZES="${BATCH_SIZES:-1 10 100 500 1000}"
REWRITES="${REWRITES:-off on}"
DURATION="${DURATION:-10s}"
WARMUP="${WARMUP:-3s}"
REPEAT="${REPEAT:-3}"
THREADS="${THREADS:-4}"
ROWS="${ROWS:-50000}"
WORKLOAD="${WORKLOAD:-batch-insert}"
RESULTS_DIR="${RESULTS_DIR:-results}"

ROOT="$(cd "$(dirname "${0}")/.." && pwd)"

log() { echo "$*" >&2; }

main() {
    cd "${ROOT}"

    # Build the reactor once here so every swept cell can run with BUILD=0.
    log "building the reactor once for the whole sweep"
    "${ROOT}/mvnw" -q -DskipTests install
    "${ROOT}/mvnw" -q dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/bench-cp.txt

    local total=0 size rewrite
    for size in ${BATCH_SIZES}; do
        for rewrite in ${REWRITES}; do
            total=$((total + 1))
        done
    done
    log "sweep: ${total} driver-triples (batch sizes [${BATCH_SIZES}] x rewrite [${REWRITES}]), repeat=${REPEAT}"

    local n=0
    for size in ${BATCH_SIZES}; do
        for rewrite in ${REWRITES}; do
            n=$((n + 1))
            log "=== [${n}/${total}] batch-size=${size} rewrite=${rewrite} ==="
            BUILD=0 REWRITE="${rewrite}" BATCH_SIZE="${size}" \
                URL="${URL}" WORKLOAD="${WORKLOAD}" \
                DURATION="${DURATION}" WARMUP="${WARMUP}" REPEAT="${REPEAT}" \
                THREADS="${THREADS}" ROWS="${ROWS}" \
                RESULTS_DIR="${RESULTS_DIR}" OUTPUT=csv \
                "${ROOT}/scripts/run-pgjava-vs-pgjdbc.sh"
        done
    done

    log "sweep done. results in ${RESULTS_DIR}/"
}

main "$@"
