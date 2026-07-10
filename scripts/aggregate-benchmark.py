#!/usr/bin/env python3
"""Aggregate a multi-workload driver benchmark (scripts/benchmark.sh output).

Groups every CSV row by (workload, driver, rewrite mode) -- driver and mode parsed
from the `# label=` line -- and reports the MEDIAN across repeats for ops/sec and
bytes/op. batch-insert appears once per swept rewrite mode (default, rewrite, and
rewrite arrays -- the last is compat-only); every other workload once. Percentiles
are not averaged, so they are omitted here (see the raw CSVs).

Usage: aggregate-benchmark.py <results-dir>
"""
import csv
import glob
import os
import re
import statistics
import sys

DRIVERS = ["pg-java-native", "pg-java-compat", "pgjdbc"]

# Preferred display order; workloads not listed here sort after, alphabetically.
ORDER = [
    "select-1", "select-by-id", "select-rows", "prepared", "insert", "update",
    "returning", "types", "copy", "copy-out", "mixed", "batch-insert",
]


def parse_label(label):
    """pg-java-native-b100 -> (pg-java-native, ""); ...-b100-rw -> (..., "rw");
    ...-b100-rwarr -> (..., "rwarr")."""
    m = re.match(r"^(.+)-b\d+(?:-(rwarr|rw))?$", label)
    if m:
        return m.group(1), m.group(2) or ""
    return label, ""


def load(path):
    with open(path) as f:
        lines = f.readlines()
    label = None
    for ln in lines:
        if ln.startswith("# label="):
            label = ln.strip().split("=", 1)[1]
    rows = list(csv.DictReader(l for l in lines if not l.startswith("#")))
    return label, rows


MODE_NAMES = {"": "default", "rw": "rewrite", "rwarr": "rewrite arrays"}


def display_name(workload, mode):
    if workload == "batch-insert":
        return f"batch-insert ({MODE_NAMES.get(mode, mode)})"
    return workload


def main():
    d = sys.argv[1] if len(sys.argv) > 1 else "results/benchmark"
    # cells[(workload, mode)][driver] -> list of per-repeat rows
    cells = {}
    for path in glob.glob(os.path.join(d, "*.csv")):
        label, rows = load(path)
        if not label:
            continue
        driver, mode = parse_label(label)
        for r in rows:
            wl = r.get("workload")
            if not wl:
                continue
            cells.setdefault((wl, mode), {}).setdefault(driver, []).append(r)

    def wl_sort(key):
        wl, mode = key
        rank = ORDER.index(wl) if wl in ORDER else len(ORDER)
        # "" < "rw" < "rwarr" lexicographically: default, rewrite, rewrite arrays.
        return (rank, wl, mode)

    keys = sorted(cells, key=wl_sort)

    def med(rows, col):
        # Skip blank/missing/unparseable cells: allocation (bytes_per_op) is not
        # recorded for every cell, so a column can be empty for some repeats.
        vals = []
        for r in rows:
            raw = r.get(col, "")
            if raw is None or raw == "":
                continue
            try:
                vals.append(float(raw))
            except ValueError:
                continue
        return statistics.median(vals) if vals else None

    # workload col is left-aligned; every numeric/ratio col is right-aligned.
    headers = ["workload", "pg-java-native", "pg-java-compat", "pgjdbc",
               "native/pgjdbc", "compat/pgjdbc"]
    aligns = ["l", "r", "r", "r", "r", "r"]

    def build_rows(metric):
        rows = []
        for key in keys:
            vals = {drv: med(cells[key].get(drv, []), metric) for drv in DRIVERS}
            cols = [f"{vals[drv]:,.0f}" if vals[drv] is not None else "-" for drv in DRIVERS]

            def ratio(drv):
                if vals[drv] and vals["pgjdbc"]:
                    return f"{100 * vals[drv] / vals['pgjdbc']:.0f}%"
                return ""

            rows.append([display_name(*key)] + cols +
                        [ratio("pg-java-native"), ratio("pg-java-compat")])
        return rows

    def print_table(title, rows):
        widths = [len(h) for h in headers]
        for row in rows:
            for i, cell in enumerate(row):
                widths[i] = max(widths[i], len(cell))

        def fmt(cells):
            out = [c.rjust(widths[i]) if aligns[i] == "r" else c.ljust(widths[i])
                   for i, c in enumerate(cells)]
            return "| " + " | ".join(out) + " |"

        sep = ["-" * (widths[i] - 1) + ":" if aligns[i] == "r" else "-" * widths[i]
               for i in range(len(headers))]
        print(f"\n{title}\n")
        print(fmt(headers))
        print("| " + " | ".join(sep) + " |")
        for row in rows:
            print(fmt(row))

    print_table("### Throughput by workload (median ops/sec across repeats)",
                build_rows("ops_per_sec"))
    print_table("### Allocation -- bytes/op (median across repeats, lower is better)",
                build_rows("bytes_per_op"))


if __name__ == "__main__":
    main()
