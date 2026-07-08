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
    log "step 1: building compat uber-jar (mvn -Pcompat-uber)"
    ( cd "$REPO_ROOT" && mvn -q -pl pg-java-pgjdbc-compat -am -Pcompat-uber -DskipTests package ) \
        || die "compat uber-jar build failed"
    UBER_JAR="$(ls -t "$REPO_ROOT"/pg-java-pgjdbc-compat/target/*-uber.jar 2>/dev/null | head -1)"
    [ -n "$UBER_JAR" ] && [ -f "$UBER_JAR" ] || die "uber-jar not produced under pg-java-pgjdbc-compat/target"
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

classify() {
    local root; root="$(detect_test_root)"
    CLASSIFY_DIR="$WORK_DIR/classify"
    log "step 4: classifying test files under ${root#$CHECKOUT/}"
    local args=(--symbols "$SYMBOLS" --root "$root" --out-dir "$CLASSIFY_DIR")
    FIXTURES_DIR="$(detect_fixtures_root)"
    if [ -n "$FIXTURES_DIR" ]; then
        log "        shared test-support root: ${FIXTURES_DIR#$CHECKOUT/}"
        args+=(--fixtures-root "$FIXTURES_DIR")
    else
        log "        no separate test-support root found (support lives in the test tree)"
    fi
    python3 "$HERE/classify.py" "${args[@]}" || die "classification failed"
    log "        exclude list: $CLASSIFY_DIR/exclude.txt"
}

# --- steps 5+: not yet wired --------------------------------------------------
pending_steps() {
    log ""
    log "next steps (not yet implemented):"
    log "  T5  Gradle init script: swap :pgjdbc main -> uber-jar, apply excludes"
    log "  T6  iterative compile-and-exclude loop (merge into exclude list)"
    log "  T7  test-support floor check (TestUtil et al. must compile)"
    log "  T8  DB provisioning (reuse pgjdbc's prepared server, pg=$PG_VERSION)"
    log "  T9  run pgjdbc test task, capture JUnit XML"
    log "  T10 aggregate one categorized report"
}

main() {
    log "=== pgjdbc compat suite: ref=$REF pg=$PG_VERSION ==="
    resolve_uber_jar
    clone_pgjdbc
    extract_symbols
    classify
    pending_steps
    log ""
    log "=== classification complete; artifacts under $WORK_DIR ==="
}

main
