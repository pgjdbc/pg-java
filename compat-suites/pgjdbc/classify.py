#!/usr/bin/env python3
#
# T4: static import scanner / classifier.
#
# Decide, for every pgjdbc test source file, whether it is "portable" (compiles
# against our compat uber-jar) or "internal" (imports an org.postgresql type we
# do not ship, so it cannot compile and must be excluded from the test source
# set). This is the primary, deterministic classification pass. The iterative
# compile-and-exclude loop (T6) is the safety net for the rarer cases a static
# import scan cannot see: fully-qualified references in method bodies, and
# member-level or visibility mismatches.
#
# The set of types a test file may legally reference under org.postgresql is:
#     provided-by-compat  UNION  defined-in-the-pgjdbc-test-tree
# The second half matters: pgjdbc's own test infrastructure lives under
# org.postgresql.test.* (TestUtil and friends), is compiled from the test
# sources, and must count as available or nearly everything would be flagged.
#
# A file is internal if ANY of its org.postgresql imports resolves to neither
# set. We record the offending symbol(s) as the reason, which flows into the
# report's "excluded (internal)" bucket.
#
# Usage:
#   classify.py --symbols provided.txt --root <srcDir> [--root <srcDir> ...] \
#               --out-dir <dir> [--assume-symbols extra.txt]
#
# Outputs written to --out-dir:
#   exclude.txt          ant-style paths (relative to a srcDir), one per line
#   portable.txt         same, for the files that stay in
#   classification.json  full detail including the reason per excluded file
#
# --assume-symbols is a what-if analysis aid: it takes a file of hypothetical
# org.postgresql FQNs (one per line, # comments allowed) and reports which
# currently-excluded files WOULD become portable if compat shipped them. The
# normal outputs (exclude.txt, portable.txt) are unaffected -- the what-if
# result goes to stderr and an "assume" block in classification.json -- so the
# flag is safe to use on a pipeline out-dir. It quantifies the static rescue
# set of a candidate API addition before any code is written; the compile loop
# may still exclude some rescued files for body-level references.

import argparse
import json
import os
import re
import sys

PG = "org.postgresql."

# Matches: import [static] <fqn>[.*] ;  anchored at line start (ignoring indent).
IMPORT_RE = re.compile(r"^\s*import\s+(static\s+)?([\w.]+(?:\.\*)?)\s*;", re.MULTILINE)
PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)\s*;", re.MULTILINE)
# Public/other top-level type declared in a file; used to learn test-defined types.
TYPE_DECL_RE = re.compile(
    r"^\s*(?:public\s+|final\s+|abstract\s+|sealed\s+|non-sealed\s+)*"
    r"(?:class|interface|enum|record|@interface)\s+(\w+)",
    re.MULTILINE,
)


def strip_line_comments(text):
    # Cheap // stripping so a commented-out import is not counted. Block comments
    # and string literals are left to the compile-loop safety net; they almost
    # never carry a fake import in pgjdbc's test tree.
    return re.sub(r"//[^\n]*", "", text)


def java_files(root):
    for dirpath, _dirs, files in os.walk(root):
        for f in files:
            if f.endswith(".java"):
                yield os.path.join(dirpath, f)


def package_of(text):
    m = PACKAGE_RE.search(text)
    return m.group(1) if m else ""


def test_defined_types(roots):
    """Every top-level type declared anywhere in the test tree, as a dotted FQN."""
    defined = set()
    for root in roots:
        for path in java_files(root):
            with open(path, encoding="utf-8", errors="replace") as fh:
                text = fh.read()
            pkg = package_of(text)
            for name in TYPE_DECL_RE.findall(text):
                defined.add(f"{pkg}.{name}" if pkg else name)
    return defined


def imports_of(text):
    """Return list of (is_static, fqn_or_wildcard) for org.postgresql imports."""
    out = []
    for is_static, target in IMPORT_RE.findall(strip_line_comments(text)):
        if target.startswith(PG):
            out.append((bool(is_static), target))
    return out


def type_available(fqn, available_types):
    """
    True if fqn or any enclosing prefix of it is an available type. The prefix
    walk resolves nested types: `import a.b.Outer.Inner` is legal whenever Outer
    exists, but declaration scanning (test_defined_types) only records top-level
    types, so Inner itself is never in the set. Packages are not types, so a
    prefix hit can only be a genuine enclosing type.
    """
    parts = fqn.split(".")
    for i in range(len(parts), 1, -1):
        if ".".join(parts[:i]) in available_types:
            return True
    return False


def resolve(is_static, target, available_types, available_pkgs):
    """
    Return None if the import resolves, else a human-readable reason string.
    available_types: dotted FQNs known to exist. available_pkgs: package names
    that contain at least one known type (used only for wildcard imports).
    """
    if target.endswith(".*"):
        # Non-static wildcard: import org.postgresql.pkg.* -- resolves if we
        # provide anything in that package. Static wildcard on a type is handled
        # below by trimming the ".*".
        pkg = target[:-2]
        if not is_static:
            if pkg in available_pkgs or type_available(pkg, available_types):
                return None
            return f"wildcard import of unprovided package {pkg}"
        target = pkg  # static wildcard: import static org.postgresql.pkg.Type.*

    if is_static:
        # import static a.b.C.MEMBER -> the resolvable type is a.b.C. Trim the
        # trailing member and check the enclosing type is available.
        enclosing = target.rsplit(".", 1)[0]
        if type_available(enclosing, available_types):
            return None
        return f"static import from unprovided type {enclosing}"

    if type_available(target, available_types):
        return None
    return f"import of unprovided type {target}"


def missing_symbols(text, available_types, available_pkgs):
    """The org.postgresql imports in a file that do NOT resolve, as bare FQNs."""
    out = []
    for is_static, target in imports_of(text):
        if resolve(is_static, target, available_types, available_pkgs):
            # Normalize to the type FQN so counts aggregate cleanly.
            sym = target[:-2] if target.endswith(".*") else target
            if is_static and not target.endswith(".*"):
                sym = sym.rsplit(".", 1)[0]
            out.append(sym)
    return sorted(set(out))


def scan_files(roots, available_types, available_pkgs):
    """Classify each file under roots as portable ([]) or a list of missing syms."""
    portable, excluded = [], []
    for root in roots:
        for path in java_files(root):
            rel = os.path.relpath(path, root).replace(os.sep, "/")
            with open(path, encoding="utf-8", errors="replace") as fh:
                miss = missing_symbols(fh.read(), available_types, available_pkgs)
            if miss:
                excluded.append({"path": rel, "abs": path, "missing": miss})
            else:
                portable.append({"path": rel, "abs": path})
    return portable, excluded


def classify(test_roots, fixtures_roots, provided):
    # Types the test tree defines for itself (tests + fixtures) count as
    # available: they are compiled from source alongside the tests.
    defined = test_defined_types(test_roots + fixtures_roots)
    available = set(provided) | defined
    pkgs = {t.rsplit(".", 1)[0] for t in available if "." in t}

    # The floor: internal org.postgresql types the shared fixtures need but we
    # do not provide. Until these resolve, the fixtures (TestUtil et al.) do not
    # compile and NO test runs, whatever the per-file test classification says.
    _, fx_excluded = scan_files(fixtures_roots, available, pkgs)
    floor = sorted({s for e in fx_excluded for s in e["missing"]})

    # Test-file classification against what we provide today.
    portable, excluded = scan_files(test_roots, available, pkgs)

    # Projection: if the floor set were provided, how many currently-excluded
    # test files would become portable? Quantifies the floor's leverage over the
    # suite, not just over the fixtures.
    available2 = available | set(floor)
    pkgs2 = {t.rsplit(".", 1)[0] for t in available2 if "." in t}
    portable2, _ = scan_files(test_roots, available2, pkgs2)

    return {
        "defined": defined,
        "floor": floor,
        "fixtures_excluded": fx_excluded,
        "portable": portable,
        "excluded": excluded,
        "portable_if_floor_filled": len(portable2),
    }


def load_symbols(path):
    with open(path) as f:
        return {line.strip() for line in f
                if line.strip() and not line.lstrip().startswith("#")}


def main(argv):
    ap = argparse.ArgumentParser(description="Classify pgjdbc test files portable vs internal.")
    ap.add_argument("--symbols", required=True, help="provided-symbols file from extract-symbols.py")
    ap.add_argument("--root", action="append", dest="test_roots", required=True,
                    help="a test source root (srcDir); repeatable")
    ap.add_argument("--fixtures-root", action="append", dest="fixtures_roots", default=[],
                    help="a shared test-fixtures source root (srcDir); repeatable")
    ap.add_argument("--provided-source-root", action="append", dest="provided_source_roots", default=[],
                    help="a source root whose declared types count as available but are neither "
                         "classified nor floor-checked (e.g. the slimmed support tree, which adds "
                         "trivial internal utilities like util.GT the uber-jar does not ship); repeatable")
    ap.add_argument("--out-dir", required=True, help="directory for exclude.txt/portable.txt/classification.json")
    ap.add_argument("--assume-symbols", default=None,
                    help="what-if: extra hypothetical FQNs; reports the files they would rescue "
                         "without changing exclude.txt/portable.txt")
    args = ap.parse_args(argv)

    provided = load_symbols(args.symbols)

    for root in args.test_roots + args.fixtures_roots + args.provided_source_roots:
        if not os.path.isdir(root):
            print(f"error: source root not found: {root}", file=sys.stderr)
            return 1

    # Types provided as source by the harness itself (the slimmed support tree)
    # are just as available to the compiler as the uber-jar's.
    if args.provided_source_roots:
        provided = provided | test_defined_types(args.provided_source_roots)

    r = classify(args.test_roots, args.fixtures_roots, provided)
    portable, excluded, floor = r["portable"], r["excluded"], r["floor"]

    # What-if: which currently-excluded files become portable with the assumed
    # symbols added? Analysis-only -- exclude.txt/portable.txt stay unchanged.
    assume = None
    if args.assume_symbols:
        assumed_syms = load_symbols(args.assume_symbols)
        r2 = classify(args.test_roots, args.fixtures_roots, provided | assumed_syms)
        was_excluded = {e["path"] for e in excluded}
        rescued = sorted(p["path"] for p in r2["portable"] if p["path"] in was_excluded)
        assume = {
            "symbols": sorted(assumed_syms),
            "rescued_files": rescued,
            "portable_with_assumed": len(r2["portable"]),
        }

    os.makedirs(args.out_dir, exist_ok=True)
    with open(os.path.join(args.out_dir, "exclude.txt"), "w") as f:
        f.write("".join(e["path"] + "\n" for e in excluded))
    with open(os.path.join(args.out_dir, "portable.txt"), "w") as f:
        f.write("".join(p["path"] + "\n" for p in portable))

    # Rank the most common missing symbols so the highest-leverage gaps are obvious.
    counts = {}
    for e in excluded:
        for s in e["missing"]:
            counts[s] = counts.get(s, 0) + 1
    top_missing = sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))

    total = len(portable) + len(excluded)
    summary = {
        "test_roots": args.test_roots,
        "fixtures_roots": args.fixtures_roots,
        "provided_symbols": len(provided),
        "test_defined_types": len(r["defined"]),
        "total_test_files": total,
        "portable": len(portable),
        "excluded": len(excluded),
        "portable_pct": round(100.0 * len(portable) / total, 1) if total else 0.0,
        "fixtures_floor": floor,
        "fixtures_floor_blocking": len(floor) > 0,
        "portable_if_floor_filled": r["portable_if_floor_filled"],
        "top_missing": [{"symbol": k, "files": v} for k, v in top_missing[:25]],
        "excluded_files": excluded,
    }
    if assume is not None:
        summary["assume"] = assume
    with open(os.path.join(args.out_dir, "classification.json"), "w") as f:
        json.dump(summary, f, indent=2)

    print(f"test files:   {total}", file=sys.stderr)
    print(f"portable:     {len(portable)} ({summary['portable_pct']}%)", file=sys.stderr)
    print(f"excluded:     {len(excluded)}", file=sys.stderr)
    if floor:
        print(f"FIXTURES FLOOR: {len(floor)} internal types block ALL tests until provided:", file=sys.stderr)
        for s in floor:
            print(f"    {s}", file=sys.stderr)
        print(f"  filling the floor would make {r['portable_if_floor_filled']}/{total} "
              f"test files portable (up from {len(portable)})", file=sys.stderr)
    print("top missing symbols (test files):", file=sys.stderr)
    for k, v in top_missing[:12]:
        print(f"  {v:4d}  {k}", file=sys.stderr)
    if assume is not None:
        print(f"what-if ({len(assume['symbols'])} assumed symbol(s)): "
              f"{len(assume['rescued_files'])} excluded file(s) would become statically portable "
              f"({len(portable)} -> {assume['portable_with_assumed']}):", file=sys.stderr)
        for p in assume["rescued_files"]:
            print(f"    {p}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
