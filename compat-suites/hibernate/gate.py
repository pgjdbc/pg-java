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
import json
import os
import sys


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

    base_failed, cur_failed = set(base.get("failed", [])), set(current["failed"])
    base_ki, cur_ki = set(base.get("known_incompatible", [])), set(current["known_incompatible"])

    new_failures = sorted(cur_failed - base_failed)
    fixed = sorted(base_failed - cur_failed)
    newly_ki = sorted(cur_ki - base_ki)
    dropped_ki = sorted(base_ki - cur_ki)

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
