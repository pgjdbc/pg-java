#!/usr/bin/env python3
#
# T10: aggregate one categorized report from a harness run.
#
# The whole point of the suite is the four-way categorization of pgjdbc's test
# files against our compat driver:
#
#   passed             ran and passed against compat -- compat honored the behavior
#   failed             ran and failed -- a real compat gap, the signal we care about
#   skipped            ran but assumption-skipped -- server feature/version absent
#   excluded (internal) never compiled against compat -- reaches a pgjdbc internal
#                       we do not ship, annotated with the offending symbol
#
# Inputs:
#   --results-dir   dir of JUnit XML (Gradle build/test-results/test)
#   --classification classification.json from classify.py (static excludes + reasons)
#   --compile-excluded compile-excluded.json from the compile loop (extra excludes)
#   --exclude-list  the final merged exclude.txt (authoritative excluded set)
#   --ref / --pg / --compat-version  stamps for provenance
#   --out           report.json destination
#
# Prints a human summary to stderr and writes report.json.

import argparse
import glob
import json
import os
import sys
import xml.etree.ElementTree as ET


def parse_junit(results_dir):
    """Return per-testcase records from all JUnit XML files under results_dir."""
    cases = []
    for path in sorted(glob.glob(os.path.join(results_dir, "**", "*.xml"), recursive=True)):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        # A file may be a <testsuite> or a <testsuites> wrapper.
        suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
        for suite in suites:
            for tc in suite.findall("testcase"):
                status = "passed"
                if tc.find("failure") is not None or tc.find("error") is not None:
                    status = "failed"
                elif tc.find("skipped") is not None:
                    status = "skipped"
                cases.append({
                    "classname": tc.get("classname", ""),
                    "name": tc.get("name", ""),
                    "time": float(tc.get("time", "0") or 0),
                    "status": status,
                })
    return cases


def load_json(path, default):
    if path and os.path.isfile(path):
        with open(path) as f:
            return json.load(f)
    return default


def excluded_reasons(classification, compile_excluded):
    """Map each excluded file -> its reason (static missing symbol or compile error)."""
    reasons = {}
    for e in classification.get("excluded_files", []):
        reasons[e["path"]] = {
            "stage": "static-scan",
            "reason": "imports non-shipped internal: " + ", ".join(e.get("missing", [])),
        }
    for e in compile_excluded:
        # Compile-loop findings win: they are the precise compiler reason.
        reasons[e["path"]] = {
            "stage": "compile-loop",
            "reason": e.get("reason", "compile error"),
            "details": e.get("details", []),
        }
    return reasons


def top_blockers(classification, compile_excluded, excluded_files):
    """
    Aggregate exclusion reasons into a ranked blocker table: for each missing
    symbol (static scan) or normalized compiler reason (compile loop), how many
    excluded files it blocks. This is the data the improvement loop feeds on --
    it makes the highest-leverage compat gap obvious from the report alone.
    """
    excluded = set(excluded_files)
    compile_paths = {e["path"] for e in compile_excluded}
    counts = {}

    def add(key, stage, path):
        entry = counts.setdefault(key, {"blocker": key, "stage": stage, "files": 0, "examples": []})
        entry["files"] += 1
        if len(entry["examples"]) < 3:
            entry["examples"].append(path)

    for e in classification.get("excluded_files", []):
        # Compile-loop findings win for a file, same as excluded_reasons().
        if e["path"] not in excluded or e["path"] in compile_paths:
            continue
        for sym in e.get("missing", []):
            add(sym, "static-scan", e["path"])
    for e in compile_excluded:
        if e["path"] not in excluded:
            continue
        reason = e.get("reason", "compile error")
        # Fold the "symbol: ..." follow-up into the key so cannot-find-symbol
        # errors aggregate per missing symbol/method, not into one bucket.
        sym = next((d for d in e.get("details", []) if d.startswith("symbol:")), None)
        add(f"{reason} ({sym})" if sym else reason, "compile-loop", e["path"])

    return sorted(counts.values(), key=lambda c: (-c["files"], c["blocker"]))


def main(argv):
    ap = argparse.ArgumentParser(description="Aggregate the pgjdbc compat-suite report.")
    ap.add_argument("--results-dir", required=True)
    ap.add_argument("--classification", required=True)
    ap.add_argument("--compile-excluded", default=None)
    ap.add_argument("--exclude-list", required=True)
    ap.add_argument("--patched-tests", default=None,
                    help="patched-tests.json from patch-tests.py (overlay annotations)")
    ap.add_argument("--ref", default="")
    ap.add_argument("--pg", default="")
    ap.add_argument("--compat-version", default="")
    ap.add_argument("--out", required=True)
    args = ap.parse_args(argv)

    classification = load_json(args.classification, {})
    compile_excluded = load_json(args.compile_excluded, [])
    with open(args.exclude_list) as f:
        excluded_files = sorted({ln.strip() for ln in f if ln.strip()})

    reasons = excluded_reasons(classification, compile_excluded)
    cases = parse_junit(args.results_dir)

    by_status = {"passed": 0, "failed": 0, "skipped": 0}
    failed_cases, skipped_cases = [], []
    for c in cases:
        by_status[c["status"]] = by_status.get(c["status"], 0) + 1
        if c["status"] == "failed":
            failed_cases.append(f"{c['classname']}.{c['name']}")
        elif c["status"] == "skipped":
            skipped_cases.append(f"{c['classname']}.{c['name']}")

    total_files = classification.get("total_test_files", 0)
    report = {
        "ref": args.ref,
        "pg": args.pg,
        "compat_version": args.compat_version,
        "test_files_total": total_files,
        "test_files_run": total_files - len(excluded_files) if total_files else None,
        "test_files_excluded": len(excluded_files),
        "testcases": {
            "total": len(cases),
            "passed": by_status["passed"],
            "failed": by_status["failed"],
            "skipped": by_status["skipped"],
        },
        "failed": sorted(failed_cases),
        "skipped": sorted(skipped_cases),
        "excluded": [
            {"path": p, **reasons.get(p, {"stage": "unknown", "reason": ""})}
            for p in excluded_files
        ],
        # Curated overlay files: they RAN, but with some members stripped -- the
        # annotation keeps "ran" honest (N of M test methods, not full coverage).
        "patched": [
            {"path": p, **info} for p, info in sorted(load_json(args.patched_tests, {}).items())
        ],
        "top_blockers": top_blockers(classification, compile_excluded, excluded_files),
    }
    with open(args.out, "w") as f:
        json.dump(report, f, indent=2)

    tc = report["testcases"]
    print("", file=sys.stderr)
    print(f"=== pgjdbc compat-suite report  (ref={args.ref} pg={args.pg} compat={args.compat_version})",
          file=sys.stderr)
    print(f"  test files:   {total_files} total, {report['test_files_run']} run, "
          f"{report['test_files_excluded']} excluded (internal)", file=sys.stderr)
    print(f"  testcases:    {tc['total']} run  ->  {tc['passed']} passed, "
          f"{tc['failed']} failed, {tc['skipped']} skipped", file=sys.stderr)
    if failed_cases:
        print(f"  FAILED ({len(failed_cases)}) -- real compat gaps:", file=sys.stderr)
        for name in sorted(failed_cases)[:25]:
            print(f"    {name}", file=sys.stderr)
        if len(failed_cases) > 25:
            print(f"    ... and {len(failed_cases) - 25} more", file=sys.stderr)
    if report["patched"]:
        print(f"  patched (overlay, ran with members stripped): {len(report['patched'])} file(s):", file=sys.stderr)
        for p in report["patched"]:
            print(f"    {p['path']}: ran {p['tests_total'] - p['tests_dropped']}/{p['tests_total']} test methods",
                  file=sys.stderr)
    blockers = report["top_blockers"]
    if blockers:
        print(f"  top blockers among excluded files (of {len(blockers)} distinct):", file=sys.stderr)
        for b in blockers[:15]:
            print(f"    {b['files']:4d}  [{b['stage']}] {b['blocker']}", file=sys.stderr)
    print(f"  report.json -> {args.out}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
