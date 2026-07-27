#!/usr/bin/env bash
#
# Run Hibernate ORM's own integration test suite against our pg-java compat driver.
#
# See docs/plans/test-vs-hibernate.md for the full design. In short: clone
# hibernate-orm at an arbitrary git ref, publish our compat uber-jar into a local
# Maven repo under PostgreSQL's coordinates (the GAV shadow), then run Hibernate's
# own Gradle test task with -Pdb=pgsql and our driver substituted in, and
# aggregate one categorized report.
#
# Unlike the pgjdbc suite this is a pure runtime driver swap -- Hibernate's tests
# are written against Hibernate's API, so nothing is excluded at compile time.
# Nothing here copies Hibernate source into this repo and nothing patches the
# checkout: the driver swap is injected via a Gradle init script at run time.
#
# Usage:
#   compat-suites/hibernate/run.sh <hibernate-ref> [options]
#
# Arguments:
#   <hibernate-ref>        git ref to test against (branch, tag, or commit)
#
# Options:
#   --uber-jar PATH        compat uber-jar to test (default: build it here)
#   --pg VERSION           target PostgreSQL version/image (default: 16)
#   --gradle-task TASK     Hibernate test task to run (default: :hibernate-core:test)
#   --work-dir DIR         scratch dir (default: target/hibernate-suite)
#   --external-db          do not provision; use an already-running server
#   --pg-host HOST         server host for the run (default: localhost)
#   --pg-port PORT         server port for the run (default: 5432)
#   --skip-run             stop after the GAV shadow is published (no DB, no run)
#   --skip-preflight       skip the pre-run database connectivity check
#   --baseline PATH        baseline report to gate against
#                          (default: baselines/<ref>.json next to this script)
#   --update-baseline      write the baseline from this run instead of gating
#
# Hibernate's stock `pgsql` profile connects to
#   jdbc:postgresql://<host>/hibernate_orm_test  user/pass hibernate_orm_test
# so provisioning creates exactly that db/user/pass. With --external-db, point at a
# server that already has them (or a different endpoint via --pg-host/--pg-port,
# which the init script forces onto the test tasks).

set -Eeuo pipefail

log() { echo "$*" >&2; }
die() { log "error: $*"; exit 1; }

# Never fail silently. Without this, a command that trips `set -e` (for example a
# command substitution whose pipeline is non-zero under `pipefail`) aborts the run
# with no output at all. `set -E` propagates the trap into functions and subshells.
on_err() { local rc=$?; log "error: aborted (exit $rc) at ${BASH_SOURCE[0]##*/}:${BASH_LINENO[0]:-$LINENO}"; }
trap on_err ERR

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$HERE/../.." && pwd)"

# slf4j-api version to declare in the shadow POM / bundle for preflight when none is
# found on disk. Matches the driver build's <slf4j.version>; slf4j-api is backward
# compatible, and Gradle reconciles it with Hibernate's own slf4j on the test run.
DEFAULT_SLF4J="2.0.17"

# --- defaults -----------------------------------------------------------------
HIBERNATE_REPO="${HIBERNATE_REPO:-https://github.com/hibernate/hibernate-orm.git}"
UBER_JAR=""
PG_VERSION="16"
GRADLE_TASK=":hibernate-core:test"
WORK_DIR="$REPO_ROOT/target/hibernate-suite"
EXTERNAL_DB=0
PG_HOST="localhost"
PG_PORT="5432"
SKIP_RUN=0
SKIP_PREFLIGHT=0
BASELINE=""
UPDATE_BASELINE=0

# Hibernate's pgsql profile expects these exact connection coordinates.
DB_NAME="hibernate_orm_test"
DB_USER="hibernate_orm_test"
DB_PASS="hibernate_orm_test"
SHADOW_VERSION=""   # filled from the uber-jar name

# --- args ---------------------------------------------------------------------
[ $# -ge 1 ] || die "missing <hibernate-ref>; see header for usage"
REF="$1"; shift
while [ $# -gt 0 ]; do
    case "$1" in
        --uber-jar)  UBER_JAR="$2"; shift 2 ;;
        --pg)        PG_VERSION="$2"; shift 2 ;;
        --gradle-task) GRADLE_TASK="$2"; shift 2 ;;
        --work-dir)  WORK_DIR="$2"; shift 2 ;;
        --external-db) EXTERNAL_DB=1; shift ;;
        --pg-host)   PG_HOST="$2"; shift 2 ;;
        --pg-port)   PG_PORT="$2"; shift 2 ;;
        --skip-run)  SKIP_RUN=1; shift ;;
        --skip-preflight) SKIP_PREFLIGHT=1; shift ;;
        --baseline)  BASELINE="$2"; shift 2 ;;
        --update-baseline) UPDATE_BASELINE=1; shift ;;
        *)           die "unknown option: $1" ;;
    esac
done

mkdir -p "$WORK_DIR"

# --- step 1: resolve or build the compat uber-jar -----------------------------
# Reuses the same compat-uber artifact the pgjdbc suite tests: one shaded jar that
# owns the whole org.postgresql.* namespace. Built with the repo's Maven Wrapper.
resolve_uber_jar() {
    if [ -n "$UBER_JAR" ]; then
        [ -f "$UBER_JAR" ] || die "uber-jar not found: $UBER_JAR"
        log "step 1: using provided uber-jar: $UBER_JAR"
    else
        log "step 1: building compat uber-jar (./mvnw -Pcompat-uber)"
        ( cd "$REPO_ROOT" && ./mvnw -q -pl postgresql-client-pgjdbc-compat -am -Pcompat-uber -DskipTests package ) \
            || die "compat uber-jar build failed"
        UBER_JAR="$(ls -t "$REPO_ROOT"/postgresql-client-pgjdbc-compat/target/*-uber.jar 2>/dev/null | head -1)"
        [ -n "$UBER_JAR" ] && [ -f "$UBER_JAR" ] || die "uber-jar not produced under postgresql-client-pgjdbc-compat/target"
        log "        built: $UBER_JAR"
    fi
    # Version to publish the GAV shadow under, taken from the uber-jar name
    # (postgresql-client-pgjdbc-compat-<version>-uber.jar).
    SHADOW_VERSION="$(basename "$UBER_JAR" | sed -E 's/^.*-([0-9][^-]*(-SNAPSHOT)?)-uber\.jar$/\1/')"
    [ -n "$SHADOW_VERSION" ] || die "could not derive a version from uber-jar name: $UBER_JAR"
}

# --- step 2: clone hibernate-orm at the ref -----------------------------------
clone_hibernate() {
    local dest="$WORK_DIR/hibernate-orm"
    if [ -d "$dest/.git" ]; then
        log "step 2: reusing existing checkout at $dest (fetching $REF)"
        ( cd "$dest" && git fetch --depth 1 origin "$REF" && git checkout -q FETCH_HEAD ) \
            || die "failed to fetch/checkout ref $REF"
    else
        log "step 2: cloning $HIBERNATE_REPO @ $REF"
        if ! git clone --depth 1 --branch "$REF" "$HIBERNATE_REPO" "$dest" 2>/dev/null; then
            log "        shallow branch/tag clone failed; trying fetch of raw ref"
            rm -rf "$dest"; mkdir -p "$dest"
            ( cd "$dest" \
                && git init -q \
                && git remote add origin "$HIBERNATE_REPO" \
                && ( git fetch --depth 1 origin "$REF" || git fetch origin ) \
                && git checkout -q FETCH_HEAD ) \
                || die "failed to obtain ref $REF from $HIBERNATE_REPO"
        fi
    fi
    RESOLVED_SHA="$(cd "$dest" && git rev-parse HEAD)"
    log "        checked out $RESOLVED_SHA"
    CHECKOUT="$dest"
}

# The slf4j-api jar the compat driver expects at runtime (scoped provided in the
# uber-jar). Search the harness's own lib dir (bundled into the container image),
# then the local Maven repo (populated after any compat build), then the Gradle
# cache. Newest wins. Used to declare the shadow POM's slf4j dep and to run the
# standalone preflight probe. Guards missing dirs and never returns non-zero, so it
# is safe inside a `set -e` command substitution even when nothing is found.
find_slf4j_api() {
    local dirs=() d
    for d in "$HERE/lib" "$HOME/.m2/repository/org/slf4j/slf4j-api" "$HOME/.gradle/caches"; do
        [ -d "$d" ] && dirs+=("$d")
    done
    [ ${#dirs[@]} -gt 0 ] || return 0
    find "${dirs[@]}" -name 'slf4j-api-*.jar' 2>/dev/null | grep -vE 'sources|javadoc' | sort -V | tail -1 || true
}

slf4j_version_from_jar() {
    local jar; jar="$1"
    [ -n "$jar" ] || { echo ""; return; }
    basename "$jar" | sed -E 's/^slf4j-api-(.*)\.jar$/\1/'
}

# --- step 3: publish the GAV shadow -------------------------------------------
publish_shadow() {
    SHADOW_REPO="$WORK_DIR/m2-shadow"
    rm -rf "$SHADOW_REPO"; mkdir -p "$SHADOW_REPO"
    local slf4j_jar slf4j_ver
    slf4j_jar="$(find_slf4j_api)"
    slf4j_ver="$(slf4j_version_from_jar "$slf4j_jar")"
    # Always declare slf4j-api in the shadow POM so Gradle resolves it onto the test
    # runtime; fall back to the pinned default when no local jar was found to read a
    # version from. The jar itself is only needed for the standalone preflight probe.
    [ -n "$slf4j_ver" ] || slf4j_ver="$DEFAULT_SLF4J"
    log "step 3: publishing GAV shadow org.postgresql:postgresql:$SHADOW_VERSION -> $SHADOW_REPO"
    log "        declaring slf4j-api $slf4j_ver in the shadow POM"
    python3 "$HERE/publish-shadow.py" \
        --uber-jar "$UBER_JAR" --version "$SHADOW_VERSION" --repo "$SHADOW_REPO" \
        --slf4j-version "$slf4j_ver" >/dev/null || die "GAV-shadow publish failed"
}

# --- step 4: database provisioning (a plain container matching the pgsql profile) -
PROVISIONED=0
CONTAINER_NAME="hibernate-suite-pg"
teardown_db() {
    [ "$PROVISIONED" -eq 1 ] || return 0
    log "        tearing down provisioned Postgres"
    docker rm -f "$CONTAINER_NAME" >/dev/null 2>&1 || true
    PROVISIONED=0
}

provision_db() {
    if [ "$EXTERNAL_DB" -eq 1 ]; then
        log "step 4: using external server at $PG_HOST:$PG_PORT (db/user/pass '$DB_NAME')"
        return 0
    fi
    command -v docker >/dev/null 2>&1 || die "docker required to provision (use --external-db)"
    log "step 4: provisioning Postgres $PG_VERSION (db/user/pass '$DB_NAME') on $PG_PORT"
    docker rm -f "$CONTAINER_NAME" >/dev/null 2>&1 || true
    trap teardown_db EXIT
    docker run -d --name "$CONTAINER_NAME" \
        -e POSTGRES_USER="$DB_USER" -e POSTGRES_PASSWORD="$DB_PASS" -e POSTGRES_DB="$DB_NAME" \
        -p "$PG_PORT:5432" "postgres:$PG_VERSION" >/dev/null \
        || die "failed to start Postgres container (use --external-db to target a running server)"
    PROVISIONED=1
    PG_HOST="localhost"
    # Wait for readiness so preflight/tests do not race the container's first boot.
    local i
    for i in $(seq 1 30); do
        if docker exec "$CONTAINER_NAME" pg_isready -U "$DB_USER" -d "$DB_NAME" >/dev/null 2>&1; then
            log "        Postgres is ready"
            return 0
        fi
        sleep 1
    done
    die "provisioned Postgres did not become ready in time"
}

# The JDBC endpoint override -- only needed when the server is not on the
# profile's default host/port. Echoes the -D flags (empty when the stock
# endpoint is used).
#
# This has to be Hibernate's own dbHost property, not a test system property:
# the pgsql profile's url/user/pass are substituted into hibernate.properties by
# a ReplaceTokens filter when test resources are processed, so the test JVM reads
# them off the classpath and never looks at -Djdbc.url. dbHost is interpolated
# into that url before substitution, and it takes a "host:port" pair. The user,
# password, and database name are fixed in the profile, which is why the harness
# provisions the server with exactly those values.
endpoint_override_props() {
    if [ "$PG_HOST" = "localhost" ] && [ "$PG_PORT" = "5432" ]; then
        return 0
    fi
    printf -- '-DdbHost=%s:%s' "$PG_HOST" "$PG_PORT"
}

# --- step 4b: preflight database connectivity ---------------------------------
preflight_db() {
    if [ "$SKIP_PREFLIGHT" -eq 1 ]; then
        log "step 4b: preflight skipped (--skip-preflight)"
        return 0
    fi
    local url="jdbc:postgresql://$PG_HOST:$PG_PORT/$DB_NAME"
    local slf4j; slf4j="$(find_slf4j_api)"
    if [ -z "$slf4j" ]; then
        log "step 4b: preflight skipped -- no slf4j-api jar found for the standalone probe"
        log "         (the test run still gets slf4j-api transitively from the shadow POM)"
        return 0
    fi
    log "step 4b: preflight -- connecting to $url with the compat driver"
    local out
    if out="$(java -cp "$UBER_JAR:$slf4j" "$HERE/Preflight.java" "$url" "$DB_USER" "$DB_PASS" 2>&1)"; then
        log "        preflight OK: connected as '$DB_USER' and ran SELECT 1"
    else
        printf '%s\n' "$out" | grep -v '^SLF4J' >&2
        die "preflight connection to $url (db/user '$DB_NAME') failed -- start/fix the server before running (use --skip-preflight to bypass)"
    fi
}

# --- step 5: run Hibernate's Gradle test task under the init script -----------
run_tests() {
    INIT_SCRIPT="$HERE/harness.init.gradle.kts"
    log "step 5: running Hibernate's $GRADLE_TASK under the init script (-Pdb=pgsql)"
    local rlog="$WORK_DIR/test-run.log"
    # Test failures are the signal we want, not a harness error -- --continue runs
    # every test despite failures so the report can bucket them.
    #
    # --no-build-cache: Hibernate's build configures a remote Gradle build cache
    # (Develocity). An anonymous external run cannot read it -- the cache endpoint
    # returns an HTML error page, which Gradle rejects with "Not in GZIP format" and
    # fails every cacheable task (xjc, the ANTLR parser generation, jaxb) before any
    # test runs. Disabling the cache makes those tasks execute locally instead.
    local override; override="$(endpoint_override_props || true)"
    if ( cd "$CHECKOUT" && ./gradlew --init-script "$INIT_SCRIPT" \
            -Dcompat.repo="$WORK_DIR/m2-shadow" \
            -Dcompat.postgresqlVersion="$SHADOW_VERSION" \
            $override \
            -Pdb=pgsql \
            "$GRADLE_TASK" --console=plain --continue --no-build-cache ) >"$rlog" 2>&1; then
        log "        all executed tests passed"
    else
        log "        some tests failed or errored (expected; see the report)"
    fi
    RESULTS_DIR="$CHECKOUT"
    # Sanity: make sure the run actually produced JUnit XML somewhere.
    if ! find "$CHECKOUT" -path '*/test-results/*' -name '*.xml' -print -quit 2>/dev/null | grep -q .; then
        die "no JUnit results produced under $CHECKOUT (see $rlog)"
    fi
}

# --- step 6: aggregate the one categorized report -----------------------------
aggregate_report() {
    REPORT_JSON="$WORK_DIR/report.json"
    log "step 6: aggregating the categorized report"
    python3 "$HERE/report.py" \
        --results-dir "$RESULTS_DIR" \
        --deny-list "$HERE/deny-list.txt" \
        --ref "$RESOLVED_SHA" --pg "$PG_VERSION" --compat-version "$SHADOW_VERSION" \
        --out "$REPORT_JSON" \
        || die "report aggregation failed"
}

# --- step 7: baseline diff + CI gate ------------------------------------------
gate() {
    if [ -z "$BASELINE" ]; then
        local safe_ref; safe_ref="$(printf '%s' "$REF" | tr '/ ' '__')"
        BASELINE="$HERE/baselines/$safe_ref.json"
    fi
    if [ "$UPDATE_BASELINE" -eq 1 ]; then
        log "step 7: updating baseline $BASELINE"
        python3 "$HERE/gate.py" --report "$REPORT_JSON" --baseline "$BASELINE" --update \
            || die "baseline update failed"
        return 0
    fi
    log "step 7: gating against baseline $BASELINE"
    if python3 "$HERE/gate.py" --report "$REPORT_JSON" --baseline "$BASELINE"; then
        GATE_RC=0
    else
        GATE_RC=$?
    fi
}

main() {
    log "=== Hibernate compat suite: ref=$REF pg=$PG_VERSION ==="
    resolve_uber_jar
    clone_hibernate
    publish_shadow
    if [ "$SKIP_RUN" -eq 1 ]; then
        log ""
        log "=== --skip-run: GAV shadow published; stopping before the run ==="
        return 0
    fi
    provision_db
    preflight_db
    run_tests
    aggregate_report
    GATE_RC=0
    gate
    log ""
    log "=== done; report at $REPORT_JSON, artifacts under $WORK_DIR ==="
    return "$GATE_RC"
}

main
