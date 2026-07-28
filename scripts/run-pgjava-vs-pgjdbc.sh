#!/usr/bin/env bash
#
# Runs the postgresql-client-bench workload suite against three driver surfaces on ONE shared
# PostgreSQL server, so pg-java can be compared to pgjdbc on equal footing:
#
#   1. pg-java-native  -- the native driver (org.postgresql.client.jdbc.PgDriver)
#   2. pg-java-compat  -- the pgjdbc-compat driver (org.postgresql.Driver)
#   3. pgjdbc          -- real pgjdbc (only if PGJDBC_JAR points at its jar)
#
# The driver is never bundled into the bench: each cell loads its driver with
# --driver-jar, and every cell is stamped with --label so the report is unambiguous
# even though pg-java-compat reports the pgjdbc driver name (N4.2).
#
# Usage:
#   URL='jdbc:postgresql://localhost:5432/bench' DB_USER=bench DB_PASSWORD=bench \
#     PGJDBC_JAR=/path/to/postgresql-42.7.4.jar \
#     scripts/run-pgjava-vs-pgjdbc.sh
#
# Environment:
#   URL         JDBC URL of a server you supply (required)
#   DB_USER     database user (default: bench)
#   DB_PASSWORD database password (default: bench)
#   PGJDBC_JAR  path to a pgjdbc jar; if unset it is fetched into .drivers/ via
#               scripts/fetch-driver.sh (so the pgjdbc cell always runs)
#   PGJDBC_VERSION pgjdbc version to fetch when PGJDBC_JAR is unset (default: the
#               latest release read from Maven Central)
#   REWRITE     off|on|arrays -- batch-rewrite selection per driver; labels get a suffix
#                 on:     each driver's pgjdbc-boolean rewrite (rewriteBatchUsingArrays
#                         for native, reWriteBatchedInserts for compat/pgjdbc); -rw
#                 arrays: the compat cell ONLY, with the native array rewrite passed
#                         through (rewriteBatchUsingArrays=on); -rwarr. Native under
#                         REWRITE=on already runs the array rewrite and pgjdbc has no
#                         array rewrite, so those cells would duplicate or mislead.
#   WORKLOAD    workload selection (default: all)
#   DURATION    measured length per workload (default: 20s)
#   WARMUP      warmup length (default: 5s)
#   THREADS     worker threads (default: 8)
#   ROWS        dataset size loaded once up front (default: 100000)
#   BATCH_SIZE  rows per batched iteration (default: 100)
#   REPEAT      measured repeats per cell; report aggregates them (default: 1)
#   OUTPUT      table|json|csv (default: csv)
#   RESULTS_DIR where result files are written (default: results)
#
# Requires network access on the first run (Maven resolves the build plugins and the
# runtime dependency tree). Run against a LOCAL server so driver overhead is not swamped
# by network latency.

set -euo pipefail

URL="${URL:?set URL to a JDBC URL, e.g. jdbc:postgresql://localhost:5432/bench}"
DB_USER="${DB_USER:-bench}"
DB_PASSWORD="${DB_PASSWORD:-bench}"
WORKLOAD="${WORKLOAD:-all}"
DURATION="${DURATION:-20s}"
WARMUP="${WARMUP:-5s}"
THREADS="${THREADS:-8}"
ROWS="${ROWS:-100000}"
BATCH_SIZE="${BATCH_SIZE:-100}"
REPEAT="${REPEAT:-1}"
BUILD="${BUILD:-1}"
OUTPUT="${OUTPUT:-csv}"
RESULTS_DIR="${RESULTS_DIR:-results}"
# Empty by default: the latest pgjdbc release is resolved on demand (see main) only
# when no PGJDBC_JAR is supplied. Set PGJDBC_VERSION to pin a specific release.
PGJDBC_VERSION="${PGJDBC_VERSION:-}"
# REWRITE=on turns on batch-rewrite per driver: rewriteBatchUsingArrays=on for the
# native driver, reWriteBatchedInserts=true for compat/pgjdbc (compat maps the latter
# onto the multi-values rewrite). REWRITE=arrays runs just the compat cell with the
# native array rewrite passed through (rewriteBatchUsingArrays=on), labelled -rwarr.
# Default off.
REWRITE="${REWRITE:-off}"

ROOT="$(cd "$(dirname "${0}")/.." && pwd)"

# Narration goes to stderr; the real output of this script is the result files.
log() { echo "$*" >&2; }

ext() { case "${OUTPUT}" in json) echo json ;; csv) echo csv ;; *) echo txt ;; esac; }

# Latest stable pgjdbc release, read from the <release> element of Maven Central's
# maven-metadata.xml. Prints the version on stdout. Fails hard if it can't be resolved
# rather than guessing a version -- set PGJDBC_VERSION to run without this lookup.
latest_pgjdbc_version() {
    local metadata_url="https://repo1.maven.org/maven2/org/postgresql/postgresql/maven-metadata.xml"
    local version=""
    version="$(curl -fsSL "${metadata_url}" 2>/dev/null \
        | grep -oE '<release>[^<]+</release>' | head -1 \
        | sed -E 's#</?release>##g')" || true
    if [ -z "${version}" ]; then
        log "error: could not resolve latest pgjdbc version from Maven Central"
        log "       set PGJDBC_VERSION to pin a release, or PGJDBC_JAR to supply a jar"
        exit 1
    fi
    echo "${version}"
}

# run_cell <label> <driver-cp> <driver-class> [--prop k=v ...]
run_cell() {
    local label="${1}" driver_jars="${2}" driver_class="${3}"; shift 3
    local out="${RESULTS_DIR}/${label}_${STAMP}.$(ext)"
    log "${label}"
    local class_arg=()
    [ -n "${driver_class}" ] && class_arg=(--driver-class "${driver_class}")
    # Every cell loads --rows into the shared schema idempotently and reuses it.
    java -jar "${BENCH_JAR}" \
        --driver-jar "${driver_jars}" "${class_arg[@]}" "$@" \
        --url "${URL}" --user "${DB_USER}" --password "${DB_PASSWORD}" \
        --label "${label}" --workload "${WORKLOAD}" \
        --threads "${THREADS}" --duration "${DURATION}" --warmup "${WARMUP}" \
        --rows "${ROWS}" --batch-size "${BATCH_SIZE}" --repeat "${REPEAT}" \
        --output "${OUTPUT}" --output-file "${out}" \
        --setup \
        || log "   (cell ${label} exited nonzero; see ${out})"
    log "   -> ${out}"
}

# The module's own jar, excluding the classifier artifacts that share its prefix.
#
# -uber matters and is not hypothetical: the compat suites build an uber jar into the same
# target/, it sorts BEFORE the plain jar ('-' < '.'), and a plain `ls | head -1` therefore picked
# it -- silently benchmarking whatever code that jar was built from. Benchmark run 014 measured a
# stale compat driver that way. Fail loudly rather than guess when the jar is missing.
module_jar() {
    local module="${1}"
    local jar
    jar="$(ls "${module}"/target/"${module}"-*.jar 2>/dev/null \
        | grep -v -- '-sources' | grep -v -- '-javadoc' | grep -v -- '-uber' | head -1)"
    if [ -z "${jar}" ]; then
        echo "no ${module} jar in ${module}/target -- run the build first" >&2
        exit 1
    fi
    echo "${jar}"
}

main() {
    cd "${ROOT}"

    # If no pgjdbc jar was supplied, fetch it into the local .drivers/ cache so the
    # real-pgjdbc comparison cell always runs. Set PGJDBC_JAR to override, or
    # PGJDBC_VERSION to pick a different pgjdbc release. Arrays mode never runs the
    # pgjdbc cell, so don't resolve a jar for it.
    if [ -z "${PGJDBC_JAR:-}" ] && [ "${REWRITE}" != "arrays" ]; then
        if [ -z "${PGJDBC_VERSION}" ]; then
            PGJDBC_VERSION="$(latest_pgjdbc_version)"
            log "resolved latest pgjdbc release: ${PGJDBC_VERSION} (set PGJDBC_VERSION to pin)"
        fi
        log "resolving pgjdbc ${PGJDBC_VERSION} into .drivers/ (set PGJDBC_JAR to override)"
        PGJDBC_JAR="$("${ROOT}/scripts/fetch-driver.sh" "org.postgresql:postgresql:${PGJDBC_VERSION}")"
    fi

    STAMP="$(date +%Y%m%d-%H%M%S)"
    mkdir -p "${RESULTS_DIR}"

    # Build everything, then materialize each module's runtime classpath to its target/ dir.
    # mdep.outputFile is resolved against each module's basedir, so prefix it with target/ to
    # keep the generated files out of the source tree (target/ is git-ignored). BUILD=0 skips
    # this (the target/ jars + bench-cp.txt from a prior build are reused) -- the batch-size
    # sweep builds once up front and skips it for every cell after.
    if [ "${BUILD}" != "0" ]; then
        log "building the reactor (bench jar + module jars + dependency classpaths)"
        "${ROOT}/mvnw" -q -DskipTests install
        "${ROOT}/mvnw" -q dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/bench-cp.txt
    else
        log "skipping build (BUILD=0); reusing existing target/ artifacts"
    fi

    BENCH_JAR="postgresql-client-bench/target/postgresql-client-bench.jar"

    # Native driver classpath: the jdbc module jar + its runtime dependency tree.
    local native_jar
    native_jar="$(module_jar postgresql-client-jdbc)"
    local NATIVE_CP="${native_jar}:$(cat postgresql-client-jdbc/target/bench-cp.txt)"

    # Compat driver classpath: the compat module jar + its runtime dependency tree (which
    # already pulls in jdbc/core/protocol).
    local compat_jar
    compat_jar="$(module_jar postgresql-client-pgjdbc-compat)"
    local COMPAT_CP="${compat_jar}:$(cat postgresql-client-pgjdbc-compat/target/bench-cp.txt)"

    # Per-driver batch-rewrite props and the label suffix, keyed off REWRITE. The
    # batch size is always part of the label so a batch-size sweep's result files are
    # self-describing and never collide.
    local suffix="-b${BATCH_SIZE}" native_prop=() jdbc_prop=()
    if [ "${REWRITE}" = "on" ] || [ "${REWRITE}" = "true" ]; then
        suffix="${suffix}-rw"
        native_prop=(--prop rewriteBatchUsingArrays=on)
        jdbc_prop=(--prop reWriteBatchedInserts=true)
        log "batch-rewrite ON (native: rewriteBatchUsingArrays=on, compat/pgjdbc: reWriteBatchedInserts=true)"
    elif [ "${REWRITE}" = "arrays" ]; then
        # The array rewrite through the compat driver: the native property passes through
        # untranslated. Only the compat cell runs -- native's REWRITE=on cell already IS the
        # array rewrite, and pgjdbc has no array rewrite to compare.
        suffix="${suffix}-rwarr"
        jdbc_prop=(--prop rewriteBatchUsingArrays=on)
        log "batch-rewrite ARRAYS (compat: rewriteBatchUsingArrays=on passed through; native/pgjdbc cells skipped)"
    fi
    log "batch-size=${BATCH_SIZE} repeat=${REPEAT} duration=${DURATION} warmup=${WARMUP}"

    if [ "${REWRITE}" != "arrays" ]; then
        run_cell "pg-java-native${suffix}" "${NATIVE_CP}" "" "${native_prop[@]}"
    fi
    run_cell "pg-java-compat${suffix}" "${COMPAT_CP}" "org.postgresql.Driver" "${jdbc_prop[@]}"
    if [ "${REWRITE}" = "arrays" ]; then
        log "native/pgjdbc cells skipped in arrays mode (native REWRITE=on already uses arrays; pgjdbc has none)"
    elif [ -n "${PGJDBC_JAR:-}" ]; then
        run_cell "pgjdbc${suffix}" "${PGJDBC_JAR}" "org.postgresql.Driver" "${jdbc_prop[@]}"
    else
        log "pgjdbc cell skipped (set PGJDBC_JAR to include it)"
    fi

    log "done. results in ${RESULTS_DIR}/ (stamp ${STAMP})"
}

main "$@"
