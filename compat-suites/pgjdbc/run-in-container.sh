#!/usr/bin/env bash
#
# T12: run the whole pgjdbc compat suite in a throwaway container.
#
# Inputs are just the pgjdbc ref and the compat uber-jar (built here if omitted);
# everything else -- JDK, git, python, the Docker CLI, the harness -- lives in the
# runner image. Database provisioning is REUSED from pgjdbc's own compose stack,
# driven through the mounted host Docker socket.
#
# The one subtlety that makes socket-driven provisioning correct: pgjdbc's compose
# bind-mounts paths from the checkout, and the HOST daemon resolves them. So the
# work dir (which holds the checkout) is mounted at an IDENTICAL path inside and
# outside the container -- then a path the CLI computes inside the container is a
# real path on the host. We also share the host network so the runner reaches the
# Postgres the stack publishes on the host.
#
# Usage:
#   compat-suites/pgjdbc/run-in-container.sh <pgjdbc-ref> [--uber-jar PATH] [run.sh options...]
#
# Examples:
#   compat-suites/pgjdbc/run-in-container.sh REL42.7.13 --pg 16
#   compat-suites/pgjdbc/run-in-container.sh REL42.7.13 --uber-jar /path/to/postgresql-uber.jar
#
# Any extra options are passed straight through to run.sh (e.g. --pg, --skip-run,
# --update-baseline). Note: provisioning publishes Postgres on host port 5432, so a
# server already bound there will conflict -- stop it first, or pass --external-db
# --pg-host <host> to target an existing one instead.

set -euo pipefail

log() { echo "$*" >&2; }
die() { log "error: $*"; exit 1; }

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$HERE/../.." && pwd)"
IMAGE="${PGJDBC_SUITE_IMAGE:-pgjdbc-compat-suite}"

[ $# -ge 1 ] || die "missing <pgjdbc-ref>; see header for usage"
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
    log "building compat uber-jar (mvn -Pcompat-uber)"
    ( cd "$REPO_ROOT" && mvn -q -pl postgresql-client-pgjdbc-compat -am -Pcompat-uber -DskipTests package ) \
        || die "compat uber-jar build failed"
    UBER_JAR="$(ls -t "$REPO_ROOT"/postgresql-client-pgjdbc-compat/target/*-uber.jar 2>/dev/null | head -1)"
fi
[ -n "$UBER_JAR" ] && [ -f "$UBER_JAR" ] || die "uber-jar not found: $UBER_JAR"
UBER_JAR="$(cd "$(dirname "$UBER_JAR")" && pwd)/$(basename "$UBER_JAR")"

# Host work dir, mounted at the SAME absolute path inside the container so that
# pgjdbc's compose bind-mounts (resolved by the host daemon) point at real paths.
WORKDIR_HOST="${PGJDBC_SUITE_WORKDIR:-$REPO_ROOT/target/pgjdbc-suite-container}"
mkdir -p "$WORKDIR_HOST"

log "building runner image $IMAGE"
docker build -t "$IMAGE" "$HERE" >&2 || die "image build failed"

# Run as the invoking user, not root: everything the harness writes lands in the
# host-mounted work dir, and root-owned artifacts there outlive the container and
# break host-side builds (observed: a root-owned .gradle/daemon dir failing a
# source-tree walk). The docker socket's group is added so the CLI can still
# drive provisioning, and HOME points into the work dir so Gradle and the
# preflight's local-repo lookup have a writable, user-owned home.
DOCKER_SOCK_GID="$(stat -c %g /var/run/docker.sock 2>/dev/null || echo 0)"

log "running suite in a throwaway container (ref=$REF)"
log "  work dir : $WORKDIR_HOST (mounted identically in/out)"
log "  uber-jar : $UBER_JAR"
exec docker run --rm \
    -v /var/run/docker.sock:/var/run/docker.sock \
    -v "$WORKDIR_HOST:$WORKDIR_HOST" \
    -v "$UBER_JAR:$UBER_JAR:ro" \
    --user "$(id -u):$(id -g)" \
    --group-add "$DOCKER_SOCK_GID" \
    -e HOME="$WORKDIR_HOST" \
    -e GRADLE_USER_HOME="$WORKDIR_HOST/.gradle" \
    --network host \
    "$IMAGE" \
    "$REF" --uber-jar "$UBER_JAR" --work-dir "$WORKDIR_HOST" "${PASSTHROUGH[@]}"
