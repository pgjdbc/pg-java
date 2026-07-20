#!/usr/bin/env bash
#
# Runs the full integration test suite locally against multiple PostgreSQL
# versions, mirroring the GitHub Actions integration matrix (.github/workflows/ci.yml)
# as a plain bash loop.
#
# Usage:
#   scripts/run-integration-matrix.sh              # default matrix: 9.1 .. 18
#   scripts/run-integration-matrix.sh 16 18        # only these versions
#   scripts/run-integration-matrix.sh postgres:17  # full image refs work too
#
# Each value is passed to -Dpg.it.image. Bare values like "16" are expanded to
# "postgres:16"; anything containing ":" or "/" is used as-is, so pinned or
# third-party images (e.g. someorg/postgres:8.4) can be tested directly.
#
# Like the CI matrix (fail-fast: false), a failing leg does not stop the loop;
# all legs run and a summary is printed at the end. Exits nonzero if any leg
# failed. Each run's logs go to a unique, timestamped directory under
# target/it-matrix/ (e.g. target/it-matrix/20260711-142530/), so repeated runs
# never clobber each other. A "latest" symlink points at the most recent run.

set -euo pipefail

to_image() {
    local v="$1"
    case "$v" in
        *:*|*/*) echo "$v" ;;
        *)       echo "postgres:$v" ;;
    esac
}

main() {
    cd "$(dirname "$0")/.."

    local versions=("$@")
    if [ ${#versions[@]} -eq 0 ]; then
        versions=(9.1 9.2 9.3 9.4 9.5 9.6 10 11 12 13 14 15 16 17 18)
    fi

    local log_dir="target/it-matrix/$(date +%Y%m%d-%H%M%S)"
    mkdir -p "$log_dir"
    ln -sfn "$(basename "$log_dir")" "target/it-matrix/latest"
    echo "==> Logs for this run: $log_dir"

    declare -A results
    local failed=0
    local v image log_file

    for v in "${versions[@]}"; do
        image="$(to_image "$v")"
        log_file="$log_dir/$(echo "$image" | tr ':/' '__').log"
        echo "==> Integration tests against $image (log: $log_file)"

        if ./mvnw -B -ntp verify -Pintegration-tests -Dpg.it.image="$image" >"$log_file" 2>&1; then
            results["$image"]="PASS"
            echo "    PASS"
        else
            results["$image"]="FAIL"
            failed=1
            echo "    FAIL (see $log_file)"
        fi
    done

    echo
    echo "=== Integration matrix summary ==="
    for v in "${versions[@]}"; do
        image="$(to_image "$v")"
        printf '%-30s %s\n' "$image" "${results[$image]}"
    done

    return "$failed"
}

main "$@"
