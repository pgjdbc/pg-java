#!/usr/bin/env bash
#
# Starts (or stops) a benchmark-tuned PostgreSQL server in Docker for the
# postgresql-client-bench comparison harness. The tuning here is the canonical set that
# ManagedPostgres applies to its Testcontainers server, so an external server
# started by this script and a --pg managed server are timed on equal footing:
#
#   fsync=off synchronous_commit=off full_page_writes=off shared_buffers=512MB
#
# These make the server durability-unsafe on purpose -- we are timing the
# driver, not the disk. NEVER point real data at this.
#
# Usage:
#   scripts/pg-docker.sh up      # start (default) and wait until it accepts connections
#   scripts/pg-docker.sh down    # stop and remove the container
#   scripts/pg-docker.sh status  # show whether it is running
#   scripts/pg-docker.sh logs    # tail the server log
#
# Environment:
#   PG_IMAGE   postgres image (default: postgres:16)
#   PG_NAME    container name  (default: postgresql-client-bench-db)
#   PG_PORT    host port       (default: 5432)
#   DB_USER    role + database (default: bench)
#   DB_PASSWORD password       (default: bench)
#
# Connection URL once up:
#   jdbc:postgresql://localhost:${PG_PORT}/${DB_USER}

set -euo pipefail

PG_IMAGE="${PG_IMAGE:-postgres:16}"
PG_NAME="${PG_NAME:-postgresql-client-bench-db}"
PG_PORT="${PG_PORT:-5432}"
DB_USER="${DB_USER:-bench}"
DB_PASSWORD="${DB_PASSWORD:-bench}"

# Diagnostics go to stderr so stdout stays clean for capturable output (status, URL).
log() { echo "$*" >&2; }

pg_up() {
    if docker ps -a --format '{{.Names}}' | grep -qx "${PG_NAME}"; then
        log "container ${PG_NAME} already exists; starting it if stopped"
        docker start "${PG_NAME}" >/dev/null
    else
        log "starting ${PG_IMAGE} as ${PG_NAME} on localhost:${PG_PORT} (user/db=${DB_USER})"
        docker run -d \
            --name "${PG_NAME}" \
            -e POSTGRES_USER="${DB_USER}" \
            -e POSTGRES_PASSWORD="${DB_PASSWORD}" \
            -e POSTGRES_DB="${DB_USER}" \
            -p "${PG_PORT}:5432" \
            "${PG_IMAGE}" \
            -c fsync=off \
            -c synchronous_commit=off \
            -c full_page_writes=off \
            -c shared_buffers=512MB >/dev/null
    fi

    printf 'waiting for postgres to accept connections' >&2
    for _ in $(seq 1 60); do
        if docker exec "${PG_NAME}" pg_isready -U "${DB_USER}" -d "${DB_USER}" >/dev/null 2>&1; then
            log " -- ready"
            echo "jdbc:postgresql://localhost:${PG_PORT}/${DB_USER}"
            return 0
        fi
        printf '.' >&2
        sleep 1
    done
    log " -- TIMED OUT"
    docker logs --tail 30 "${PG_NAME}" >&2 || true
    return 1
}

main() {
    local cmd="${1:-up}"
    case "${cmd}" in
        up)     pg_up ;;
        down)   log "removing ${PG_NAME}"; docker rm -f "${PG_NAME}" >/dev/null 2>&1 || true ;;
        status) docker ps --filter "name=^/${PG_NAME}$" --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}' ;;
        logs)   docker logs -f "${PG_NAME}" ;;
        *)      log "usage: ${0} {up|down|status|logs}"; exit 2 ;;
    esac
}

main "$@"
