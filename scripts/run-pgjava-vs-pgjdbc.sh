#!/usr/bin/env bash
#
# Runs the pg-java-bench workload suite against three driver surfaces on ONE shared
# PostgreSQL server, so pg-java can be compared to pgjdbc on equal footing:
#
#   1. pg-java-native  -- the native driver (com.jackdb.pgjava.jdbc.PgDriver)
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
#   PGJDBC_JAR  path to a pgjdbc jar; if unset, the pgjdbc cell is skipped
#   WORKLOAD    workload selection (default: all)
#   DURATION    measured length per workload (default: 20s)
#   WARMUP      warmup length (default: 5s)
#   THREADS     worker threads (default: 8)
#   ROWS        dataset size loaded once up front (default: 100000)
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
OUTPUT="${OUTPUT:-csv}"
RESULTS_DIR="${RESULTS_DIR:-results}"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

ext() { case "$OUTPUT" in json) echo json ;; csv) echo csv ;; *) echo txt ;; esac; }
stamp="$(date +%Y%m%d-%H%M%S)"
mkdir -p "$RESULTS_DIR"

echo ">> building the reactor (bench jar + module jars + dependency classpaths)"
# Build everything, then materialize each module's runtime classpath to its target/ dir.
# mdep.outputFile is resolved against each module's basedir, so prefix it with target/ to
# keep the generated files out of the source tree (target/ is git-ignored).
mvn -q -DskipTests install
mvn -q dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/bench-cp.txt

BENCH_JAR="pg-java-bench/target/pg-java-bench.jar"

# Native driver classpath: the jdbc module jar + its runtime dependency tree.
native_jar="$(ls pg-java-jdbc/target/pg-java-jdbc-*.jar | grep -v sources | grep -v javadoc | head -1)"
NATIVE_CP="${native_jar}:$(cat pg-java-jdbc/target/bench-cp.txt)"

# Compat driver classpath: the compat module jar + its runtime dependency tree (which
# already pulls in jdbc/core/protocol).
compat_jar="$(ls pg-java-pgjdbc-compat/target/pg-java-pgjdbc-compat-*.jar | grep -v sources | grep -v javadoc | head -1)"
COMPAT_CP="${compat_jar}:$(cat pg-java-pgjdbc-compat/target/bench-cp.txt)"

run_cell() {
    local label="$1" driver_jars="$2" driver_class="$3"
    local out="${RESULTS_DIR}/${label}_${stamp}.$(ext)"
    echo ">> ${label}"
    local class_arg=()
    [ -n "$driver_class" ] && class_arg=(--driver-class "$driver_class")
    # --setup on the first cell, --cleanup on the last, are handled by the caller order;
    # here every cell loads --rows into the shared schema idempotently and reuses it.
    java -jar "$BENCH_JAR" \
        --driver-jar "$driver_jars" "${class_arg[@]}" \
        --url "$URL" --user "$DB_USER" --password "$DB_PASSWORD" \
        --label "$label" --workload "$WORKLOAD" \
        --threads "$THREADS" --duration "$DURATION" --warmup "$WARMUP" \
        --rows "$ROWS" --output "$OUTPUT" --output-file "$out" \
        --setup \
        || echo "   (cell ${label} exited nonzero; see ${out})"
    echo "   -> ${out}"
}

run_cell "pg-java-native" "$NATIVE_CP" ""
run_cell "pg-java-compat" "$COMPAT_CP" "org.postgresql.Driver"
if [ -n "${PGJDBC_JAR:-}" ]; then
    run_cell "pgjdbc" "$PGJDBC_JAR" "org.postgresql.Driver"
else
    echo ">> pgjdbc cell skipped (set PGJDBC_JAR to include it)"
fi

echo ">> done. results in ${RESULTS_DIR}/ (stamp ${stamp})"
