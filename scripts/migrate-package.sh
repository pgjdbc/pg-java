#!/usr/bin/env bash
#
# Move one package segment from com.jackdb.pgjava.<segment> to
# org.postgresql.client.<segment>, then verify the result (ADR-0022).
#
#   scripts/migrate-package.sh protocol      move one segment and check
#   scripts/migrate-package.sh               run the checks only
#
# The segments are disjoint prefixes, so they move one per commit and the build
# stays green in between. Docs, CI, and scripts are deliberately untouched here;
# they land in their own commits per docs/plans/package-migration.md.
#
# Three pitfalls this encodes, each of which produced a wrong tree during the
# rehearsal and none of which is visible by reading the diff:
#
#   1. Strip the whole com/jackdb/pgjava suffix to find the source root. Walking
#      up with dirname twice leaves a stray com/ and nests the moved tree one
#      level deep.
#   2. Substitute the path form FIRST, and escape the dots in the dotted form.
#      An unescaped com.jackdb.pgjava is a regex whose dots also match /, so it
#      rewrites paths into the dotted spelling and silently breaks jacoco/shade
#      excludes.
#   3. META-INF/native-image/<groupId>/ legitimately uses a dotted directory
#      name, so the check for (2) must allow it.
set -euo pipefail

OLD_DOT='com.jackdb.pgjava'
NEW_DOT='org.postgresql.client'
OLD_PATH='com/jackdb/pgjava'
NEW_PATH='org/postgresql/client'

cd "$(dirname "$0")/.."

# Files this script may rewrite: everything except the trees that migrate separately.
rewritable() {
    git ls-files \
        | grep -v '^docs/' \
        | grep -v '^\.github/' \
        | grep -v '^scripts/' \
        | grep -v '^compat-suites/' \
        | grep -v '^README\.md$' \
        | grep -v '^AGENTS\.md$' \
        | grep -v '^CLAUDE\.md$'
}

move_segment() {
    local seg="$1"
    echo "== moving $OLD_DOT.$seg -> $NEW_DOT.$seg =="

    while read -r d; do
        local root="${d%/$OLD_PATH/$seg}"          # pitfall 1: strip, do not walk up
        mkdir -p "$root/$NEW_PATH"
        git mv "$d" "$root/$NEW_PATH/$seg"
        rmdir -p --ignore-fail-on-non-empty "$root/$OLD_PATH" 2>/dev/null || true
        echo "  moved $d"
    done < <(find . -type d -path "*/src/*/java/$OLD_PATH/$seg" -not -path './.git/*' | sort)

    local changed=0 f
    while read -r f; do
        [ -f "$f" ] || continue
        case "$f" in *.crt|*.key|*.crl|*.hex) continue ;; esac
        if LC_ALL=C grep -qF -e "$OLD_DOT.$seg" -e "$OLD_PATH/$seg" "$f" 2>/dev/null; then
            # pitfall 2: path form first, dots escaped in the dotted form
            sed -i "s|$OLD_PATH/$seg|$NEW_PATH/$seg|g; s|${OLD_DOT//./\\.}\.$seg|$NEW_DOT.$seg|g" "$f"
            changed=$((changed + 1))
        fi
    done < <(rewritable)
    echo "  rewrote $changed files"
}

check() {
    local fail=0
    echo "== checks =="

    # A mis-nested move leaves .../java/com/org/postgresql/...
    if find . -type d -path '*/java/com/org' -not -path './.git/*' | grep -q .; then
        echo "  FAIL: mis-nested move (found */java/com/org):"
        find . -type d -path '*/java/com/org' -not -path './.git/*' | sed 's/^/    /'
        fail=1
    else
        echo "  OK: no mis-nested source directories"
    fi

    # pitfall 3: the native-image metadata directory is legitimately dotted, and the
    # migration plan quotes the bug signature as a worked example.
    local dotted
    dotted="$(git grep -nI -e "${NEW_DOT//./\\.}/" \
        | grep -v 'META-INF/native-image/' \
        | grep -v '^docs/plans/package-migration.md:' || true)"
    if [ -n "$dotted" ]; then
        echo "  FAIL: dotted package used where a path was meant:"
        printf '%s\n' "$dotted" | sed 's/^/    /'
        fail=1
    else
        echo "  OK: no dotted package used as a path"
    fi

    local bad=0 f decl dir expect
    while read -r f; do
        decl="$(sed -n 's/^package \([a-zA-Z0-9_.]*\);.*/\1/p' "$f" | head -1)"
        [ -n "$decl" ] || continue
        dir="$(dirname "$f")"
        expect="$(printf '%s' "$decl" | tr '.' '/')"
        case "$dir" in
            */"$expect") ;;
            *) echo "    MISMATCH: $f declares $decl"; bad=$((bad + 1)) ;;
        esac
    done < <(git ls-files '*.java')
    if [ "$bad" -ne 0 ]; then
        echo "  FAIL: $bad package/directory mismatches"
        fail=1
    else
        echo "  OK: every declared package matches its directory"
    fi

    return "$fail"
}

if [ "$#" -ge 1 ]; then
    move_segment "$1"
fi
check
