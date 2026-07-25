#!/usr/bin/env bash
#
# Run the real pgjdbc test suite against our pg-java compat driver.
#
# See docs/plans/test-vs-pgjdbc.md for the full design. In short: clone pgjdbc
# at an arbitrary git ref, classify its test files into portable (compile
# against our compat uber-jar) vs internal (reach into pgjdbc internals we do
# not ship), then run pgjdbc's own Gradle test task with the internal files
# excluded and our driver swapped in, and aggregate one categorized report.
#
# Nothing here copies pgjdbc source into this repo and nothing patches the
# pgjdbc checkout: the driver swap and the exclusions are injected via a Gradle
# init script at run time.
#
# Usage:
#   compat-suites/pgjdbc/run.sh <pgjdbc-ref> [options]
#
# Arguments:
#   <pgjdbc-ref>            git ref to test against (branch, tag, or commit)
#
# Options:
#   --uber-jar PATH        compat uber-jar to test (default: build it here)
#   --pg VERSION           target PostgreSQL version/image (default: 16)
#   --work-dir DIR         scratch dir (default: target/pgjdbc-suite)
#   --test-root REL        test srcDir under the checkout
#                          (default: autodetect pgjdbc/src/test/java)
#   --fixtures-root REL    shared test-support srcDir under the checkout
#                          (default: autodetect testkit/src/main/java, else
#                          pgjdbc/src/testFixtures/java)
#   --external-db          do not provision; use an already-running server
#   --pg-host HOST         server host for the run (default: localhost)
#   --pg-port PORT         server port for the run (default: 5432)
#   --skip-run             stop after the test set compiles (no DB, no run/report)
#   --skip-preflight       skip the pre-run database connectivity check
#   --baseline PATH        baseline report to gate against
#                          (default: baselines/<ref>.json next to this script)
#   --update-baseline      write the baseline from this run instead of gating
#
# Currently implemented steps: 1 resolve uber-jar, 2 clone, 3 extract symbols,
# 4 classify. Steps 5+ (DB provisioning, Gradle run, report) are wired in by
# tasks T5-T11 and are stubbed with clear markers below.

set -euo pipefail

log() { echo "$*" >&2; }
die() { log "error: $*"; exit 1; }

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$HERE/../.." && pwd)"

# --- defaults -----------------------------------------------------------------
PGJDBC_REPO="${PGJDBC_REPO:-https://github.com/pgjdbc/pgjdbc.git}"
UBER_JAR=""
PG_VERSION="16"
WORK_DIR="$REPO_ROOT/target/pgjdbc-suite"
TEST_ROOT=""
FIXTURES_ROOT=""
EXTERNAL_DB=0
PG_HOST="localhost"
PG_PORT="5432"
SKIP_RUN=0
SKIP_PREFLIGHT=0
BASELINE=""
UPDATE_BASELINE=0

# --- args ---------------------------------------------------------------------
[ $# -ge 1 ] || die "missing <pgjdbc-ref>; see header for usage"
REF="$1"; shift
while [ $# -gt 0 ]; do
    case "$1" in
        --uber-jar)  UBER_JAR="$2"; shift 2 ;;
        --pg)        PG_VERSION="$2"; shift 2 ;;
        --work-dir)  WORK_DIR="$2"; shift 2 ;;
        --test-root) TEST_ROOT="$2"; shift 2 ;;
        --fixtures-root) FIXTURES_ROOT="$2"; shift 2 ;;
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
resolve_uber_jar() {
    if [ -n "$UBER_JAR" ]; then
        [ -f "$UBER_JAR" ] || die "uber-jar not found: $UBER_JAR"
        log "step 1: using provided uber-jar: $UBER_JAR"
        return
    fi
    log "step 1: building compat uber-jar (mvnw -Pcompat-uber)"
    ( cd "$REPO_ROOT" && ./mvnw -q -pl postgresql-client-pgjdbc-compat -am -Pcompat-uber -DskipTests package ) \
        || die "compat uber-jar build failed"
    UBER_JAR="$(ls -t "$REPO_ROOT"/postgresql-client-pgjdbc-compat/target/*-uber.jar 2>/dev/null | head -1)"
    [ -n "$UBER_JAR" ] && [ -f "$UBER_JAR" ] || die "uber-jar not produced under postgresql-client-pgjdbc-compat/target"
    log "        built: $UBER_JAR"
}

# --- step 2: clone pgjdbc at the ref ------------------------------------------
clone_pgjdbc() {
    local dest="$WORK_DIR/pgjdbc"
    if [ -d "$dest/.git" ]; then
        log "step 2: reusing existing checkout at $dest (fetching $REF)"
        ( cd "$dest" && git fetch --depth 1 origin "$REF" && git checkout -q FETCH_HEAD ) \
            || die "failed to fetch/checkout ref $REF"
    else
        log "step 2: cloning $PGJDBC_REPO @ $REF"
        # Shallow clone of the single ref. Works for a branch, tag, or full SHA
        # on servers that allow it; fall back to a full clone + checkout if the
        # server refuses to serve the bare SHA shallowly.
        if ! git clone --depth 1 --branch "$REF" "$PGJDBC_REPO" "$dest" 2>/dev/null; then
            log "        shallow branch/tag clone failed; trying fetch of raw ref"
            rm -rf "$dest"; mkdir -p "$dest"
            ( cd "$dest" \
                && git init -q \
                && git remote add origin "$PGJDBC_REPO" \
                && ( git fetch --depth 1 origin "$REF" || git fetch origin ) \
                && git checkout -q FETCH_HEAD ) \
                || die "failed to obtain ref $REF from $PGJDBC_REPO"
        fi
    fi
    RESOLVED_SHA="$(cd "$dest" && git rev-parse HEAD)"
    log "        checked out $RESOLVED_SHA"
    CHECKOUT="$dest"
}

# --- step 3: extract provided symbols from the uber-jar -----------------------
extract_symbols() {
    SYMBOLS="$WORK_DIR/provided-symbols.txt"
    log "step 3: extracting provided org.postgresql symbols"
    python3 "$HERE/extract-symbols.py" -o "$SYMBOLS" "$UBER_JAR" || die "symbol extraction failed"
}

# --- step 4: classify test files portable vs internal -------------------------
detect_test_root() {
    if [ -n "$TEST_ROOT" ]; then
        echo "$CHECKOUT/$TEST_ROOT"; return
    fi
    # Known pgjdbc layout across the refs we care about.
    for cand in pgjdbc/src/test/java src/test/java; do
        [ -d "$CHECKOUT/$cand" ] && { echo "$CHECKOUT/$cand"; return; }
    done
    die "could not find a test source root under $CHECKOUT (pass --test-root)"
}

# T4a: locate the shared test-support (fixtures) root for this ref.
#
# pgjdbc keeps its shared test support (TestUtil, BaseTest4, annotations, tags)
# in a source set the `test` set depends on -- and it is the compile floor for
# the whole suite. Its layout moved across refs:
#   - >= REL42.7.13: a dedicated `testkit` module (testkit/src/main/java)
#   - earlier lines: a `pgjdbc/src/testFixtures/java` source set
# Autodetect the right one so the classifier counts its types as available and
# reports its non-shipped org.postgresql types as the floor.
detect_fixtures_root() {
    if [ -n "${FIXTURES_ROOT:-}" ]; then
        echo "$CHECKOUT/$FIXTURES_ROOT"; return
    fi
    for cand in testkit/src/main/java pgjdbc/src/testFixtures/java src/testFixtures/java; do
        [ -d "$CHECKOUT/$cand" ] && { echo "$CHECKOUT/$cand"; return; }
    done
    # No shared support source set (very old refs put TestUtil in the test tree
    # itself); the classifier still works, it just has no separate floor to check.
    echo ""
}

# The pgjdbc driver's own main source root (for copying the trivial internal
# utilities into the slimmed support). Mirrors the :postgresql -> pgjdbc/ mapping.
detect_main_root() {
    for cand in pgjdbc/src/main/java src/main/java; do
        [ -d "$CHECKOUT/$cand" ] && { echo "$CHECKOUT/$cand"; return; }
    done
    die "could not find a main source root under $CHECKOUT"
}

# Classification runs AFTER slim-support so the types the harness provides as
# source (the slimmed support tree, including the trivial internal utilities
# like util.GT) count as available -- otherwise a test file whose only missing
# import is harness-provided would be excluded even though it compiles.
classify() {
    local root="$TESTROOT"
    CLASSIFY_DIR="$WORK_DIR/classify"
    log "step 4: classifying test files under ${root#$CHECKOUT/}"
    local args=(--symbols "$SYMBOLS" --root "$root" --out-dir "$CLASSIFY_DIR")
    if [ -n "$FIXTURES_DIR" ]; then
        args+=(--fixtures-root "$FIXTURES_DIR")
    else
        log "        no separate test-support root found (support lives in the test tree)"
    fi
    if [ -n "${SLIM_DIR:-}" ]; then
        args+=(--provided-source-root "$SLIM_DIR")
    fi
    python3 "$HERE/classify.py" "${args[@]}" || die "classification failed"
    log "        exclude list: $CLASSIFY_DIR/exclude.txt"
}

# --- step 5a: derive the slimmed test-support (the hybrid) ---------------------
slim_support() {
    SLIM_DIR="$WORK_DIR/slim-support"
    local main_root; main_root="$(detect_main_root)"
    log "step 5a: deriving slimmed test-support from ${FIXTURES_DIR#$CHECKOUT/}"
    [ -n "$FIXTURES_DIR" ] || die "no shared test-support root found; cannot slim (pass --fixtures-root)"
    python3 "$HERE/slim-support.py" \
        --support-root "$FIXTURES_DIR" --main-root "$main_root" --out "$SLIM_DIR" \
        || die "slim-support derivation failed"
}

# --- step 5b: curated test-file patch overlay -----------------------------------
#
# A few high-value test files reach pgjdbc internals from only a handful of their
# methods. patch-tests.py copies them into an overlay tree with just those members
# stripped; the init script compiles the overlay copy instead of the original.
# Every removal is recorded in patched-tests.json and surfaces in the report.
patch_tests() {
    PATCH_DIR="$WORK_DIR/test-overlay"
    PATCHED_JSON="$WORK_DIR/patched-tests.json"
    OVERLAID_FILE="$WORK_DIR/overlaid.txt"
    rm -rf "$PATCH_DIR"
    log "step 5b: deriving the patched-test overlay"
    python3 "$HERE/patch-tests.py" \
        --test-root "$TESTROOT" --out "$PATCH_DIR" --json "$PATCHED_JSON" \
        --harness-tests "$HERE/harness-tests" \
        >"$OVERLAID_FILE" \
        || die "patched-test overlay derivation failed"
}

# --- steps 5+6+7: init-script swap, iterative compile-and-exclude, floor check --
#
# Compile pgjdbc's test source set through the Gradle build with our init script
# (compat uber-jar swapped in for :pgjdbc main, slimmed support in for testkit,
# classifier excludes applied). Any file the compiler still rejects -- references
# the static scan missed, or a public method our compat surface lacks -- is added
# to the exclude set and we recompile, until it compiles clean or stops shrinking.
run_gradle_compile() {
    local log_file="$1"
    ( cd "$CHECKOUT" && ./gradlew --init-script "$INIT_SCRIPT" \
        -Dcompat.uberJar="$UBER_JAR" \
        -Dcompat.slimSupport="$SLIM_DIR" \
        -Dcompat.excludes="$EXCLUDE_FILE" \
        -Dcompat.testOverlay="$PATCH_DIR" \
        -Dcompat.slf4jBinding="$(find_slf4j_api)" \
        :postgresql:compileTestJava --console=plain ) >"$log_file" 2>&1
}

compile_loop() {
    INIT_SCRIPT="$HERE/harness.init.gradle.kts"
    EXCLUDE_FILE="$WORK_DIR/exclude.txt"
    # Seed the merged exclude list from the static classifier's output, minus the
    # overlaid files: their patched copies compile, and a pattern exclude would
    # suppress the overlay copy too (same relative path).
    if [ -s "$OVERLAID_FILE" ]; then
        grep -vxF -f "$OVERLAID_FILE" "$CLASSIFY_DIR/exclude.txt" >"$EXCLUDE_FILE" || true
    else
        cp "$CLASSIFY_DIR/exclude.txt" "$EXCLUDE_FILE"
    fi
    COMPILE_EXCLUDED_JSON="$WORK_DIR/compile-excluded.json"
    echo "[]" >"$COMPILE_EXCLUDED_JSON"

    local max_iter=12 i=0
    log "steps 5-7: init-script compile with iterative exclude (max $max_iter passes)"
    while : ; do
        i=$((i + 1))
        local clog="$WORK_DIR/compile-pass-$i.log"
        if run_gradle_compile "$clog"; then
            log "        pass $i: compileTestJava OK ($(wc -l < "$EXCLUDE_FILE") files excluded total)"
            COMPILE_PASSES="$i"
            return 0
        fi
        if [ "$i" -ge "$max_iter" ]; then
            log "        pass $i: still failing after $max_iter passes; see $clog"
            die "compile-and-exclude did not converge (possible support/floor gap)"
        fi
        # Which test files failed this pass?
        local pjson="$WORK_DIR/compile-pass-$i.errors.json"
        local offending
        offending="$(python3 "$HERE/parse-compile-errors.py" \
            --log "$clog" --test-root "$TESTROOT" --json "$pjson")"
        local nnew=0
        if [ -n "$offending" ]; then
            # Append newly-offending files not already excluded.
            while IFS= read -r rel; do
                [ -n "$rel" ] || continue
                if ! grep -qxF "$rel" "$EXCLUDE_FILE"; then
                    echo "$rel" >>"$EXCLUDE_FILE"
                    nnew=$((nnew + 1))
                fi
            done <<< "$offending"
            # Accumulate reasons for the report (merge this pass's detail in).
            python3 - "$COMPILE_EXCLUDED_JSON" "$pjson" <<'PY'
import json, sys
acc_path, pass_path = sys.argv[1], sys.argv[2]
with open(acc_path) as f:
    acc = json.load(f)
seen = {e["path"] for e in acc}
with open(pass_path) as f:
    data = json.load(f)
for e in data.get("offending", []):
    if e["path"] not in seen:
        acc.append(e)
        seen.add(e["path"])
with open(acc_path, "w") as f:
    json.dump(acc, f, indent=2)
PY
        fi
        if [ "$nnew" -eq 0 ]; then
            log "        pass $i: compile failed but no new test files to exclude"
            die "compile errors are outside the test tree (support/floor gap); see $clog and $pjson"
        fi
        log "        pass $i: compile failed, excluded $nnew more test file(s); recompiling"
    done
}

# --- step 8: database provisioning (reuse pgjdbc's own compose stack) ----------
PROVISIONED=0
COMPOSE_ARGS=()
teardown_db() {
    [ "$PROVISIONED" -eq 1 ] || return 0
    log "        tearing down provisioned Postgres"
    ( cd "$CHECKOUT/docker/postgres-server" && PGV="$PG_VERSION" docker compose "${COMPOSE_ARGS[@]}" down -v ) >/dev/null 2>&1 || true
    PROVISIONED=0
}

provision_db() {
    if [ "$EXTERNAL_DB" -eq 1 ]; then
        log "step 8: using external server at $PG_HOST:$PG_PORT (db/user/pass 'test')"
        return 0
    fi
    local compose_dir="$CHECKOUT/docker/postgres-server"
    [ -f "$compose_dir/docker-compose.yml" ] || die "no pgjdbc compose provisioning at $compose_dir (use --external-db)"
    COMPOSE_ARGS=(-f docker-compose.yml)
    # pgjdbc's compose file publishes on host ports 5432-5434 unconditionally.
    # When --pg-port asks for something else (say 5432 is already taken by a
    # local server), derive a sibling compose file with the host side of each
    # mapping shifted to PG_PORT..PG_PORT+2. It sits next to the original so
    # relative build/volume paths keep resolving; it is untracked and derived,
    # like build.local.properties, so the checkout's own files stay unpatched.
    # The container-internal ports are unchanged. (A compose "!override" ports
    # override would be cleaner but needs compose >= 2.24.)
    if [ "$PG_PORT" != "5432" ]; then
        local derived="$compose_dir/docker-compose.harness.yml"
        python3 - "$compose_dir/docker-compose.yml" "$derived" "$PG_PORT" <<'PY' \
            || die "failed to derive port-shifted compose file"
import sys
src, dst, base = sys.argv[1], sys.argv[2], int(sys.argv[3])
text = open(src).read()
for i, internal in enumerate((5432, 5433, 5434)):
    old = f"- {internal}:{internal}"
    if old not in text:
        sys.exit(f"expected port mapping '{old}' not found in {src}; pgjdbc compose layout drifted")
    text = text.replace(old, f"- {base + i}:{internal}")
open(dst, "w").write(text)
PY
        COMPOSE_ARGS=(-f docker-compose.harness.yml)
        log "step 8: provisioning Postgres $PG_VERSION on host port $PG_PORT via pgjdbc's compose stack"
    else
        log "step 8: provisioning Postgres $PG_VERSION via pgjdbc's own compose stack"
    fi
    trap teardown_db EXIT
    ( cd "$compose_dir" && PGV="$PG_VERSION" docker compose "${COMPOSE_ARGS[@]}" up -d --wait pgdb ) \
        || die "failed to provision Postgres (use --external-db to target a running server)"
    PROVISIONED=1
    PG_HOST="localhost"
}

# pgjdbc reads connection params from build.properties, overridable by an untracked
# build.local.properties. Only write one when the host/port differ from the default
# so we never touch the checkout's tracked files.
write_db_overrides() {
    if [ "$PG_HOST" = "localhost" ] && [ "$PG_PORT" = "5432" ]; then
        return 0
    fi
    local f="$CHECKOUT/build.local.properties"
    log "        writing $f (host=$PG_HOST port=$PG_PORT)"
    printf 'test.url.PGHOST=%s\ntest.url.PGPORT=%s\n' "$PG_HOST" "$PG_PORT" >> "$f"
}

# --- step 8b: preflight database connectivity ---------------------------------
#
# Connect to the server with the compat driver itself (a standalone one-shot Java
# program) and run SELECT 1 before starting. Without this, a down or misconfigured
# server does not fail the harness -- every test just throws a connection error and
# the report reads as a catastrophic compat regression (hundreds of "failures")
# when the real problem is the server. One real connection catches reachability,
# auth, and a missing test database in a single check, and exercises the exact
# driver the suite loads.
find_slf4j_api() {
    # The uber-jar scopes slf4j-api as provided, so supply it for the standalone probe.
    # compat depends on slf4j-api, so a copy is in the local maven repo after a build;
    # fall back to the Gradle home -- honoring GRADLE_USER_HOME, which the T12
    # container flow points at the mounted work dir. The whole Gradle home is
    # searched (not just caches/) because the wrapper distribution itself ships an
    # slf4j-api jar, which is what a fresh container has by preflight time.
    #
    # Only existing roots are searched and the pipeline result is guarded: with
    # `set -euo pipefail` a missing directory or an empty match would otherwise
    # abort the whole run silently (this bit the containerized flow, where
    # $HOME/.m2 does not exist). The caller reports the empty case. Newest wins.
    local roots=() d
    for d in "$HOME/.m2/repository/org/slf4j/slf4j-api" "${GRADLE_USER_HOME:-$HOME/.gradle}" "$HOME/.gradle"; do
        if [ -d "$d" ]; then
            roots+=("$d")
        fi
    done
    [ "${#roots[@]}" -gt 0 ] || return 0
    find "${roots[@]}" -name 'slf4j-api-*.jar' 2>/dev/null | grep -vE 'sources|javadoc' | sort -V | tail -1 || true
}

preflight_db() {
    if [ "$SKIP_PREFLIGHT" -eq 1 ]; then
        log "step 8b: preflight skipped (--skip-preflight)"
        return 0
    fi
    local url="jdbc:postgresql://$PG_HOST:$PG_PORT/test"
    log "step 8b: preflight -- connecting to $url with the compat driver"
    local slf4j; slf4j="$(find_slf4j_api)"
    [ -n "$slf4j" ] || die "cannot run preflight: no slf4j-api jar found for the driver classpath (build compat first, or pass --skip-preflight)"
    local out
    if out="$(java -cp "$UBER_JAR:$slf4j" "$HERE/Preflight.java" "$url" test test 2>&1)"; then
        log "        preflight OK: connected as user 'test' and ran SELECT 1"
    else
        printf '%s\n' "$out" | grep -v '^SLF4J' >&2
        die "preflight connection to $url (database 'test', user 'test') failed -- start/fix the server before running, otherwise every test fails and reads as a compat regression (use --skip-preflight to bypass)"
    fi
}

# --- step 9: run the compilable test set through pgjdbc's Gradle test task ------
run_tests() {
    RESULTS_DIR="$CHECKOUT/pgjdbc/build/test-results/test"
    rm -rf "$RESULTS_DIR"
    log "step 9: running pgjdbc's :postgresql:test under the init script"
    # Test failures are the signal we want, not a harness error -- keep going and
    # let the report bucket them. --continue runs every test despite failures.
    local rlog="$WORK_DIR/test-run.log"
    if ( cd "$CHECKOUT" && ./gradlew --init-script "$INIT_SCRIPT" \
            -Dcompat.uberJar="$UBER_JAR" \
            -Dcompat.slimSupport="$SLIM_DIR" \
            -Dcompat.excludes="$EXCLUDE_FILE" \
            -Dcompat.testOverlay="$PATCH_DIR" \
            -Dcompat.slf4jBinding="$(find_slf4j_api)" \
            :postgresql:test --console=plain --continue ) >"$rlog" 2>&1; then
        log "        all executed tests passed"
    else
        log "        some tests failed or errored (expected; see the report)"
    fi
    [ -d "$RESULTS_DIR" ] || die "no JUnit results produced under $RESULTS_DIR (see $rlog)"
}

# --- step 10: aggregate the one categorized report ----------------------------
aggregate_report() {
    REPORT_JSON="$WORK_DIR/report.json"
    local compat_version; compat_version="$(basename "$UBER_JAR" | sed -E 's/^.*-([0-9][^-]*(-SNAPSHOT)?)-uber\.jar$/\1/')"
    log "step 10: aggregating the categorized report"
    python3 "$HERE/report.py" \
        --results-dir "$RESULTS_DIR" \
        --classification "$CLASSIFY_DIR/classification.json" \
        --compile-excluded "$COMPILE_EXCLUDED_JSON" \
        --exclude-list "$EXCLUDE_FILE" \
        --patched-tests "$PATCHED_JSON" \
        --ref "$RESOLVED_SHA" --pg "$PG_VERSION" --compat-version "$compat_version" \
        --out "$REPORT_JSON" \
        || die "report aggregation failed"
}

# --- step 11: baseline diff + CI gate -----------------------------------------
gate() {
    if [ -z "$BASELINE" ]; then
        local safe_ref; safe_ref="$(printf '%s' "$REF" | tr '/ ' '__')"
        BASELINE="$HERE/baselines/$safe_ref.json"
    fi
    if [ "$UPDATE_BASELINE" -eq 1 ]; then
        log "step 11: updating baseline $BASELINE"
        python3 "$HERE/gate.py" --report "$REPORT_JSON" --baseline "$BASELINE" --update \
            || die "baseline update failed"
        return 0
    fi
    log "step 11: gating against baseline $BASELINE"
    # Propagate the gate's verdict: nonzero on regression so this can gate CI.
    # Guard with `if` so `set -e` does not abort before we capture the code.
    if python3 "$HERE/gate.py" --report "$REPORT_JSON" --baseline "$BASELINE"; then
        GATE_RC=0
    else
        GATE_RC=$?
    fi
}

main() {
    log "=== pgjdbc compat suite: ref=$REF pg=$PG_VERSION ==="
    resolve_uber_jar
    clone_pgjdbc
    extract_symbols
    TESTROOT="$(detect_test_root)"
    FIXTURES_DIR="$(detect_fixtures_root)"
    [ -n "$FIXTURES_DIR" ] && log "shared test-support root: ${FIXTURES_DIR#$CHECKOUT/}"
    slim_support
    patch_tests
    classify
    compile_loop
    if [ "$SKIP_RUN" -eq 1 ]; then
        log ""
        log "=== --skip-run: test set compiles against compat; stopping before the run ==="
        return 0
    fi
    provision_db
    write_db_overrides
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
