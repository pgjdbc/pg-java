#!/usr/bin/env python3
#
# H7: aggregate one categorized report from a Hibernate compat-suite run.
#
# Hibernate's tests are a pure runtime driver swap, so unlike the pgjdbc suite
# there is no "excluded (internal)" bucket -- everything compiles and runs. The
# categorization is:
#
#   passed             ran and passed against compat -- compat honored the behavior
#   failed             ran and failed -- a real ORM-level compat gap, the signal
#   skipped            ran but assumption-skipped -- server feature/version absent
#   known-incompatible ran and failed, but matches the curated deny-list -- a
#                      documented pgjdbc-specific quirk we do not reproduce
#
# A deny-list entry that matches a test which actually PASSED is reported as stale
# so it can be pruned.
#
# Inputs:
#   --results-dir   dir to search for JUnit XML (recursively; Hibernate writes
#                   under <module>/target|build/test-results/)
#   --deny-list     deny-list.txt (patterns -> known-incompatible, with reasons)
#   --ref / --pg / --compat-version  stamps for provenance
#   --out           report.json destination
#
# Prints a human summary to stderr and writes report.json.

import argparse
import fnmatch
import glob
import json
import os
import sys
import xml.etree.ElementTree as ET


def parse_junit(results_dir):
    """Return per-testcase records from all JUnit XML files under results_dir."""
    cases = []
    patterns = [
        os.path.join(results_dir, "**", "TEST-*.xml"),
        os.path.join(results_dir, "**", "*.xml"),
    ]
    seen_files = set()
    for pat in patterns:
        for path in sorted(glob.glob(pat, recursive=True)):
            if path in seen_files or "test-results" not in path.replace("\\", "/"):
                continue
            seen_files.add(path)
            try:
                root = ET.parse(path).getroot()
            except ET.ParseError:
                continue
            suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
            for suite in suites:
                for tc in suite.findall("testcase"):
                    fault = tc.find("failure")
                    if fault is None:
                        fault = tc.find("error")
                    if fault is not None:
                        status = "failed"
                        # The message/type attrs and body text together -- signature rules match
                        # against this to bucket failures by root cause (e.g. a harness-thrown
                        # ClassNotFoundException naming a pgjdbc-internal class).
                        failure_text = " ".join(
                            s for s in (fault.get("message", ""), fault.get("type", ""), fault.text or "") if s
                        )
                    elif tc.find("skipped") is not None:
                        status = "skipped"
                        failure_text = ""
                    else:
                        status = "passed"
                        failure_text = ""
                    cases.append({
                        "classname": tc.get("classname", ""),
                        "name": tc.get("name", ""),
                        "time": float(tc.get("time", "0") or 0),
                        "status": status,
                        "failure_text": failure_text,
                    })
    return cases


def load_deny_list(path):
    """Parse deny-list.txt into (name_entries, signature_entries).

    A name entry is a classname/method glob matched against the test's identity. A
    "signature: <substring>" entry is matched against a failed test's failure text
    instead -- one curated rule can cover many tests that fail for one root cause
    (e.g. the harness reflecting into a pgjdbc-internal class), without enumerating
    every affected class or risking a broad name glob that hides unrelated failures.
    """
    name_entries, sig_entries = [], []
    if not path or not os.path.isfile(path):
        return name_entries, sig_entries
    with open(path) as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if "#" in line:
                pat, reason = line.split("#", 1)
                pat, reason = pat.strip(), reason.strip()
            else:
                pat, reason = line.strip(), ""
            if not pat:
                continue
            if pat.startswith("signature:"):
                sig = pat[len("signature:"):].strip()
                if sig:
                    sig_entries.append((sig, reason))
            else:
                name_entries.append((pat, reason))
    return name_entries, sig_entries


def deny_match(entries, classname, name):
    """Return the reason if (classname, name) matches a name-glob deny entry, else None."""
    full = f"{classname}.{name}"
    for pat, reason in entries:
        if fnmatch.fnmatch(classname, pat) or fnmatch.fnmatch(full, pat):
            return reason or "known-incompatible (no reason recorded)"
    return None


def signature_match(entries, failure_text):
    """Return the reason if failure_text contains a signature substring, else None."""
    if not failure_text:
        return None
    for sig, reason in entries:
        if sig in failure_text:
            return reason or "known-incompatible (no reason recorded)"
    return None


def main(argv):
    ap = argparse.ArgumentParser(description="Aggregate the Hibernate compat-suite report.")
    ap.add_argument("--results-dir", required=True)
    ap.add_argument("--deny-list", default=None)
    ap.add_argument("--ref", default="")
    ap.add_argument("--pg", default="")
    ap.add_argument("--compat-version", default="")
    ap.add_argument("--out", required=True)
    args = ap.parse_args(argv)

    name_deny, sig_deny = load_deny_list(args.deny_list)
    cases = parse_junit(args.results_dir)

    passed = failed = skipped = 0
    failed_cases, skipped_cases, known_incompat, stale_deny = [], [], [], []

    for c in cases:
        name = f"{c['classname']}.{c['name']}"
        reason = deny_match(name_deny, c["classname"], c["name"])
        if c["status"] == "failed":
            # A name-glob wins; otherwise a failure-signature rule may still cover it.
            if reason is None:
                reason = signature_match(sig_deny, c["failure_text"])
            if reason is not None:
                known_incompat.append({"test": name, "reason": reason})
            else:
                failed += 1
                failed_cases.append(name)
        elif c["status"] == "skipped":
            skipped += 1
            skipped_cases.append(name)
        else:
            passed += 1
            if reason is not None:
                stale_deny.append(name)

    report = {
        "ref": args.ref,
        "pg": args.pg,
        "compat_version": args.compat_version,
        "testcases": {
            "total": len(cases),
            "passed": passed,
            "failed": failed,
            "skipped": skipped,
            "known_incompatible": len(known_incompat),
        },
        "failed": sorted(failed_cases),
        "skipped": sorted(skipped_cases),
        "known_incompatible": sorted(known_incompat, key=lambda e: e["test"]),
        "stale_deny_list": sorted(stale_deny),
    }
    with open(args.out, "w") as f:
        json.dump(report, f, indent=2)

    tc = report["testcases"]
    print("", file=sys.stderr)
    print(f"=== Hibernate compat-suite report  (ref={args.ref} pg={args.pg} compat={args.compat_version})",
          file=sys.stderr)
    print(f"  testcases:    {tc['total']} run  ->  {tc['passed']} passed, "
          f"{tc['failed']} failed, {tc['skipped']} skipped, "
          f"{tc['known_incompatible']} known-incompatible", file=sys.stderr)
    if failed_cases:
        print(f"  FAILED ({len(failed_cases)}) -- real compat gaps:", file=sys.stderr)
        for name in failed_cases[:25]:
            print(f"    {name}", file=sys.stderr)
        if len(failed_cases) > 25:
            print(f"    ... and {len(failed_cases) - 25} more", file=sys.stderr)
    if stale_deny:
        print(f"  NOTE: {len(stale_deny)} deny-listed test(s) now PASS -- prune the deny-list:",
              file=sys.stderr)
        for name in stale_deny[:10]:
            print(f"    {name}", file=sys.stderr)
    print(f"  report.json -> {args.out}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
