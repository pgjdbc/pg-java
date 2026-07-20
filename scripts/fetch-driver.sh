#!/usr/bin/env bash
#
# Resolves a JDBC driver jar into a local cache directory (.drivers/) and prints
# its path on stdout, downloading it from Maven only if it is not already cached.
# Used by the benchmark harness so the real-pgjdbc comparison cell has a jar to
# load without anyone hand-managing driver downloads.
#
# Usage:
#   scripts/fetch-driver.sh <groupId:artifactId:version>
#   scripts/fetch-driver.sh org.postgresql:postgresql:42.7.4
#
# The resolved jar path is the ONLY thing written to stdout; all progress goes to
# stderr, so callers can capture it with:
#   PGJDBC_JAR="$(scripts/fetch-driver.sh org.postgresql:postgresql:42.7.4)"
#
# Environment:
#   DRIVERS_DIR  cache directory (default: <repo>/.drivers)

set -euo pipefail

ROOT="$(cd "$(dirname "${0}")/.." && pwd)"
DRIVERS_DIR="${DRIVERS_DIR:-${ROOT}/.drivers}"

# All diagnostics go to stderr so stdout carries only the resolved jar path.
log() { echo "fetch-driver: $*" >&2; }

main() {
    local coord="${1:?usage: fetch-driver.sh <groupId:artifactId:version>}"

    local group artifact version
    IFS=':' read -r group artifact version <<<"${coord}"
    if [ -z "${group:-}" ] || [ -z "${artifact:-}" ] || [ -z "${version:-}" ]; then
        log "expected groupId:artifactId:version, got '${coord}'"
        exit 2
    fi

    mkdir -p "${DRIVERS_DIR}"
    local jar="${DRIVERS_DIR}/${artifact}-${version}.jar"

    if [ -f "${jar}" ]; then
        log "cache hit -> ${jar}"
        echo "${jar}"
        return 0
    fi

    log "${coord} not cached; resolving from Maven..."
    # dependency:copy pulls the artifact (downloading to the local repo if needed)
    # and drops the jar at an exact path we control -- no globbing the local repo.
    "${ROOT}/mvnw" -q org.apache.maven.plugins:maven-dependency-plugin:3.6.1:copy \
        -Dartifact="${coord}" \
        -DoutputDirectory="${DRIVERS_DIR}" \
        -Dmdep.stripVersion=false \
        -Dmdep.overWriteReleases=false >&2

    if [ ! -f "${jar}" ]; then
        log "expected ${jar} after copy but it is missing"
        exit 1
    fi

    log "cached -> ${jar}"
    echo "${jar}"
}

main "$@"
