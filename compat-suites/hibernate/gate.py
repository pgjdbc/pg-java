#!/usr/bin/env python3
#
# H8: baseline diff + CI gate for the Hibernate compat suite.
#
# A run's report.json is only actionable against an expectation. This compares a
# fresh report against a committed baseline and exits nonzero when the result got
# WORSE -- a test that used to pass now fails, or a test newly landed in the
# curated known-incompatible set (a coverage regression, since it stopped being a
# clean pass). An improvement (a previously-failing test now passing) never fails
# the gate; it prints a nudge to refresh the baseline.
#
# Mirrors the pgjdbc suite's gate, with "known_incompatible" in the role its
# "excluded" bucket played (there is no compile-time exclusion here).
#
# Usage:
#   gate.py --report report.json --baseline baseline.json [--update]
#
# --update writes/refreshes the baseline from the report and exits 0. Without it,
# exit 0 = no regression, 1 = regression, 2 = no baseline present.

import argparse
import collections
import json
import os
import re
import sys

# The parameter index JUnit puts at the head of a parameterized test's display
# name: "SomeTest.[7] LOAD, lazyOneToOneOwned". A classname cannot contain '[',
# so the first such group is always the class/name join, never part of the class.
INDEX_PREFIX = re.compile(r"\.\[\d+\] ")


def index_insensitive(names):
    """Key each test name so the diff ignores its parameter index.

    Hibernate does not assign those indices stably: the same failing cases come
    back under permuted indices, which a plain name diff reports as an equal
    number of regressions and fixes at once -- a standing false FAIL that has
    nothing to do with the driver. What the gate is asking is which cases
    failed, not what they were numbered.

    Dropping the index can collide, because display text alone is not unique
    (one class really does have more than one case rendering as "null, null").
    Identical keys are therefore numbered, which makes the comparison a
    multiset: two runs with the same number of "null, null" failures cancel
    out, while a run carrying one more does not. Returns {key: original name},
    so callers can report the name a run actually produced.
    """
    keys = {}
    seen = collections.Counter()
    for name in sorted(names):
        base = INDEX_PREFIX.sub(".", name, count=1)
        seen[base] += 1
        keys[base if seen[base] == 1 else f"{base}#{seen[base]}"] = name
    return keys


def baseline_from_report(report):
    """The regression-relevant projection of a report."""
    return {
        "ref": report.get("ref", ""),
        "pg": report.get("pg", ""),
        "failed": sorted(report.get("failed", [])),
        "known_incompatible": sorted(e["test"] for e in report.get("known_incompatible", [])),
        "testcase_counts": report.get("testcases", {}),
    }


def main(argv):
    ap = argparse.ArgumentParser(description="Diff a Hibernate compat-suite report against a baseline and gate.")
    ap.add_argument("--report", required=True)
    ap.add_argument("--baseline", required=True)
    ap.add_argument("--update", action="store_true", help="write the baseline from the report and exit")
    args = ap.parse_args(argv)

    with open(args.report) as f:
        report = json.load(f)
    current = baseline_from_report(report)

    if args.update:
        os.makedirs(os.path.dirname(os.path.abspath(args.baseline)), exist_ok=True)
        with open(args.baseline, "w") as f:
            json.dump(current, f, indent=2)
        print(f"baseline written: {args.baseline}", file=sys.stderr)
        return 0

    if not os.path.isfile(args.baseline):
        print(f"error: no baseline at {args.baseline}; create one with --update", file=sys.stderr)
        return 2

    with open(args.baseline) as f:
        base = json.load(f)

    base_failed, cur_failed = index_insensitive(base.get("failed", [])), index_insensitive(current["failed"])
    base_ki, cur_ki = index_insensitive(base.get("known_incompatible", [])), index_insensitive(
        current["known_incompatible"]
    )

    def only_in(left, right):
        """The names keyed in left but not right, reported as left spelled them."""
        return sorted(left[k] for k in left.keys() - right.keys())

    new_failures = only_in(cur_failed, base_failed)
    fixed = only_in(base_failed, cur_failed)
    newly_ki = only_in(cur_ki, base_ki)
    dropped_ki = only_in(base_ki, cur_ki)

    def show(title, items, limit=40):
        print(f"{title}: {len(items)}", file=sys.stderr)
        for it in items[:limit]:
            print(f"    {it}", file=sys.stderr)
        if len(items) > limit:
            print(f"    ... and {len(items) - limit} more", file=sys.stderr)

    print(f"=== gate: report vs baseline ({args.baseline})", file=sys.stderr)
    regressed = bool(new_failures) or bool(newly_ki)

    if new_failures:
        show("NEW FAILURES (regression)", new_failures)
    if newly_ki:
        show("NEWLY KNOWN-INCOMPATIBLE (coverage regression)", newly_ki)
    if fixed:
        show("newly passing (was failing)", fixed)
    if dropped_ki:
        show("no longer known-incompatible", dropped_ki)

    if regressed:
        print("gate: FAIL -- results regressed against the baseline", file=sys.stderr)
        return 1
    if fixed or dropped_ki:
        print("gate: PASS (improved) -- refresh the baseline with --update to lock it in", file=sys.stderr)
    else:
        print("gate: PASS -- no change against the baseline", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
