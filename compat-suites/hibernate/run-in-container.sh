#!/usr/bin/env bash
#
# H9: run the whole Hibernate compat suite in a throwaway container.
#
# Inputs are just the Hibernate ref and the compat uber-jar (built here if
# omitted); everything else -- JDK, git, python, the Docker CLI, the harness --
# lives in the runner image. Database provisioning is a plain postgres container
# started through the mounted host Docker socket and reached over the host network.
#
# The work dir is mounted at an identical path inside and outside the container so
# Gradle caches and artifacts persist on the host between runs; the run shares the
# host network so the runner reaches the Postgres it provisions on the host.
#
# Usage:
#   compat-suites/hibernate/run-in-container.sh <hibernate-ref> [--uber-jar PATH] [run.sh options...]
#
# Examples:
#   compat-suites/hibernate/run-in-container.sh 6.6.4 --pg 16
#   compat-suites/hibernate/run-in-container.sh main --uber-jar /path/to/postgresql-uber.jar
#
# Any extra options are passed straight through to run.sh (e.g. --pg, --skip-run,
# --gradle-task, --update-baseline). Provisioning publishes Postgres on host port
# 5432, so a server already bound there will conflict -- stop it first, or pass
# --external-db --pg-host <host> to target an existing one instead.

set -euo pipefail

log() { echo "$*" >&2; }
die() { log "error: $*"; exit 1; }

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$HERE/../.." && pwd)"
IMAGE="${HIBERNATE_SUITE_IMAGE:-hibernate-compat-suite}"

[ $# -ge 1 ] || die "missing <hibernate-ref>; see header for usage"
REF="$1"; shift

# Pull --uber-jar out of the args (so we can build one if absent); pass the rest through.
UBER_JAR=""
PASSTHROUGH=()
while [ $# -gt 0 ]; do
    case "$1" in
        --uber-jar) UBER_JAR="$2"; shift 2 ;;
        *)          PASSTHROUGH+=("$1"); shift ;;
    esac
done

command -v docker >/dev/null 2>&1 || die "docker is required on the host"

# Build the compat uber-jar on the host if one was not supplied.
if [ -z "$UBER_JAR" ]; then
    log "building compat uber-jar (./mvnw -Pcompat-uber)"
    ( cd "$REPO_ROOT" && ./mvnw -q -pl postgresql-client-pgjdbc-compat -am -Pcompat-uber -DskipTests package ) \
        || die "compat uber-jar build failed"
    UBER_JAR="$(ls -t "$REPO_ROOT"/postgresql-client-pgjdbc-compat/target/*-uber.jar 2>/dev/null | head -1)"
fi
[ -n "$UBER_JAR" ] && [ -f "$UBER_JAR" ] || die "uber-jar not found: $UBER_JAR"
UBER_JAR="$(cd "$(dirname "$UBER_JAR")" && pwd)/$(basename "$UBER_JAR")"

# Host work dir, mounted at the SAME absolute path inside the container so Gradle
# caches and artifacts persist on the host across runs.
WORKDIR_HOST="${HIBERNATE_SUITE_WORKDIR:-$REPO_ROOT/target/hibernate-suite-container}"
mkdir -p "$WORKDIR_HOST"

log "building runner image $IMAGE"
docker build -t "$IMAGE" "$HERE" >&2 || die "image build failed"

log "running suite in a throwaway container (ref=$REF)"
log "  work dir : $WORKDIR_HOST (mounted identically in/out)"
log "  uber-jar : $UBER_JAR"
exec docker run --rm \
    -v /var/run/docker.sock:/var/run/docker.sock \
    -v "$WORKDIR_HOST:$WORKDIR_HOST" \
    -v "$UBER_JAR:$UBER_JAR:ro" \
    -e GRADLE_USER_HOME="$WORKDIR_HOST/.gradle" \
    --network host \
    "$IMAGE" \
    "$REF" --uber-jar "$UBER_JAR" --work-dir "$WORKDIR_HOST" "${PASSTHROUGH[@]}"
