#!/usr/bin/env python3
#
# T6 helper: parse `compileTestJava` errors into a list of offending test files.
#
# The static import scan (classify.py) is deterministic but blind to references
# the compiler still rejects: fully-qualified names in method bodies, method- and
# member-level uses of a type whose import resolved, inherited members, and public
# methods our compat surface is missing. This parser reads a captured Gradle/javac
# log and returns every test source file that produced an error, each with the
# first compiler reason, so the harness can add them to the exclude set and
# recompile (the iterative compile-and-exclude loop).
#
# Only files under --test-root are reported: an error OUTSIDE it (e.g. in the
# slimmed test-support) is not something we can exclude our way out of -- it means
# a genuine support/floor gap, which the loop treats as non-convergence.
#
# Usage:
#   parse-compile-errors.py --log <gradle.log> --test-root <abs test srcDir>
#                           [--json out.json]
# Prints the newly-offending relative paths (one per line) to stdout; full detail
# (path + reason) to --json if given.

import argparse
import json
import os
import re
import sys

# javac error line: "  /abs/path/Foo.java:123: error: <message>"
ERROR_RE = re.compile(r"^\s*(\S.*\.java):(\d+):\s*error:\s*(.*)$")
# The "symbol:" / "location:" follow-up lines that describe a cannot-find-symbol.
DETAIL_RE = re.compile(r"^\s*(symbol|location):\s*(.*)$")


def parse(log_path, test_root):
    test_root = os.path.abspath(test_root)
    # path -> {"reason": first error text, "details": [...], "count": n}
    files = {}
    outside = []  # (abs_path, reason) errors not under test_root
    last_key = None

    with open(log_path, encoding="utf-8", errors="replace") as fh:
        for line in fh:
            m = ERROR_RE.match(line)
            if m:
                abs_path = os.path.abspath(m.group(1))
                reason = m.group(3).strip()
                if not abs_path.startswith(test_root + os.sep):
                    outside.append((abs_path, reason))
                    last_key = None
                    continue
                rel = os.path.relpath(abs_path, test_root).replace(os.sep, "/")
                entry = files.setdefault(rel, {"reason": reason, "details": [], "count": 0})
                entry["count"] += 1
                last_key = rel
                continue
            d = DETAIL_RE.match(line)
            if d and last_key is not None and len(files[last_key]["details"]) < 2:
                files[last_key]["details"].append(f"{d.group(1)}: {d.group(2).strip()}")

    return files, outside


def main(argv):
    ap = argparse.ArgumentParser(description="Parse compileTestJava errors into offending test files.")
    ap.add_argument("--log", required=True, help="captured Gradle/javac output")
    ap.add_argument("--test-root", required=True, help="absolute test source root the paths are under")
    ap.add_argument("--json", help="write full detail (path + reason) here")
    args = ap.parse_args(argv)

    if not os.path.isfile(args.log):
        print(f"error: log not found: {args.log}", file=sys.stderr)
        return 2

    files, outside = parse(args.log, args.test_root)

    result = {
        "offending": [
            {
                "path": rel,
                "reason": info["reason"],
                "details": info["details"],
                "errors": info["count"],
            }
            for rel, info in sorted(files.items())
        ],
        "outside_test_root": [{"path": p, "reason": r} for p, r in outside],
    }
    if args.json:
        with open(args.json, "w") as f:
            json.dump(result, f, indent=2)

    # stdout: the offending relative paths, for the shell loop to consume.
    for rel in sorted(files):
        print(rel)

    if outside:
        print(f"warning: {len(outside)} compile error(s) OUTSIDE the test tree "
              f"(support/floor gap, cannot exclude):", file=sys.stderr)
        for p, r in outside[:10]:
            print(f"    {p}: {r}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
