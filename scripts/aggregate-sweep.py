#!/usr/bin/env python3
"""Aggregate a batch-size sweep produced by run-batch-sweep.sh.

Each CSV cell holds one `batch-insert` row per --repeat phase. We group by
(driver, batch_size, rewrite) parsed from the `# label=` metadata and report the
MEDIAN ops/sec across repeats (matching the bench's own TableReporter summary),
plus median bytes/op and the median-throughput repeat's p99. Percentiles are not
averaged -- we take them from the repeat whose throughput is the median.

Usage: aggregate-sweep.py <results-dir>
Prints a markdown-ish table to stdout.
"""
import csv
import glob
import os
import re
import statistics
import sys


def median_row(rows):
    """Return the row whose ops_per_sec is the median across the given rows."""
    ordered = sorted(rows, key=lambda r: float(r["ops_per_sec"]))
    return ordered[len(ordered) // 2]


# Label suffix -> rewrite mode, in display order: none (off), -rw (each driver's
# pgjdbc-style rewrite), -rwarr (the compat cell with pg-java's array rewrite).
MODES = {"": "off", "rw": "on", "rwarr": "arrays"}


def parse_label(label):
    # e.g. pg-java-native-b100, pg-java-compat-b1000-rw, pg-java-compat-b1-rwarr
    m = re.match(r"^(?P<driver>.+?)-b(?P<size>\d+)(?:-(?P<mode>rwarr|rw))?$", label)
    if not m:
        return None
    return m.group("driver"), int(m.group("size")), m.group("mode") or ""


def load(path):
    label = None
    rows = []
    with open(path) as f:
        for line in f:
            if line.startswith("# label="):
                label = line.strip().split("=", 1)[1]
        f.seek(0)
        reader = csv.DictReader(r for r in f if not r.startswith("#"))
        for r in reader:
            if r.get("workload") == "batch-insert":
                rows.append(r)
    return label, rows


def main():
    d = sys.argv[1] if len(sys.argv) > 1 else "results/sweep-005"
    cells = {}  # (driver, size, mode) -> list of repeat rows
    for path in glob.glob(os.path.join(d, "*.csv")):
        label, rows = load(path)
        if not label or not rows:
            continue
        parsed = parse_label(label)
        if not parsed:
            continue
        cells.setdefault(parsed, []).extend(rows)

    drivers = ["pg-java-native", "pg-java-compat", "pgjdbc"]
    sizes = sorted({k[1] for k in cells})
    # Only the swept modes get a section (arrays only appears when swept).
    modes = [m for m in MODES if any(k[2] == m for k in cells)]

    for mode in modes:
        print(f"\n### rewrite {MODES[mode].upper()} -- median ops/sec across repeats\n")
        print("| batch | " + " | ".join(drivers) + " | native/pgjdbc |")
        print("| --: | " + " | ".join(["--:"] * len(drivers)) + " | --: |")
        for size in sizes:
            vals = {}
            for drv in drivers:
                rows = cells.get((drv, size, mode))
                vals[drv] = statistics.median(float(r["ops_per_sec"]) for r in rows) if rows else None
            cols = []
            for drv in drivers:
                cols.append(f"{vals[drv]:,.0f}" if vals[drv] is not None else "-")
            ratio = ""
            if vals["pg-java-native"] and vals["pgjdbc"]:
                ratio = f"{100 * vals['pg-java-native'] / vals['pgjdbc']:.0f}%"
            print(f"| {size} | " + " | ".join(cols) + f" | {ratio} |")

    # Allocation (median bytes/op) and p99 from the median-throughput repeat.
    print("\n### bytes/op (median across repeats) and p99_us (median-throughput repeat)\n")
    print("| driver | batch | rw | med ops/sec | bytes/op | p99_us | repeats |")
    print("| --- | --: | :-: | --: | --: | --: | :-: |")
    for drv in drivers:
        for size in sizes:
            for mode in modes:
                rows = cells.get((drv, size, mode))
                if not rows:
                    continue
                med = median_row(rows)
                med_ops = statistics.median(float(r["ops_per_sec"]) for r in rows)
                med_bpo = statistics.median(float(r["bytes_per_op"]) for r in rows)
                print(
                    f"| {drv} | {size} | {MODES[mode]} | "
                    f"{med_ops:,.0f} | {med_bpo:,.0f} | {float(med['p99_us']):,.0f} | {len(rows)} |"
                )


if __name__ == "__main__":
    main()
