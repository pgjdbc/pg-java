#!/usr/bin/env python3
#
# T3: exported-symbol extractor.
#
# Walk one or more jars (normally the single compat uber-jar) and emit the set
# of org.postgresql.* type names they provide, one dotted FQN per line, sorted.
# This set is what the classifier (classify.py) checks pgjdbc test imports
# against: an import of an org.postgresql type NOT in this set means the test
# reaches into a pgjdbc internal we do not ship, so the file cannot compile
# against compat and must be excluded.
#
# We list every class entry under org/postgresql/, including nested classes. A
# nested entry Outer$Inner.class is emitted both as the enclosing type
# (org...Outer) and in dotted form (org...Outer.Inner) so either import spelling
# resolves. Presence, not visibility, is the test here; the iterative
# compile-and-exclude loop (T6) is what catches the rarer visibility or
# member-level mismatches a static presence check cannot see.
#
# Usage:
#   extract-symbols.py JAR [JAR ...]        # prints FQNs to stdout
#   extract-symbols.py -o out.txt JAR ...   # writes to a file

import argparse
import sys
import zipfile

PREFIX = "org/postgresql/"


def symbols_from_jar(jar_path):
    out = set()
    with zipfile.ZipFile(jar_path) as zf:
        for name in zf.namelist():
            if not name.startswith(PREFIX) or not name.endswith(".class"):
                continue
            if name.endswith("module-info.class") or name.endswith("package-info.class"):
                continue
            # org/postgresql/util/PSQLState.class -> org.postgresql.util.PSQLState
            binary = name[: -len(".class")].replace("/", ".")
            # Enclosing type is always a valid provided name.
            out.add(binary.split("$", 1)[0])
            # Dotted form of any nested type resolves the Outer.Inner import spelling.
            out.add(binary.replace("$", "."))
    return out


def main(argv):
    ap = argparse.ArgumentParser(description="Extract provided org.postgresql.* symbols from jars.")
    ap.add_argument("jars", nargs="+", help="jar files to scan (normally the compat uber-jar)")
    ap.add_argument("-o", "--output", help="write to this file instead of stdout")
    args = ap.parse_args(argv)

    symbols = set()
    for jar in args.jars:
        try:
            symbols |= symbols_from_jar(jar)
        except (OSError, zipfile.BadZipFile) as e:
            print(f"error: cannot read jar {jar}: {e}", file=sys.stderr)
            return 1

    if not symbols:
        print("error: no org.postgresql.* symbols found in the given jars", file=sys.stderr)
        return 1

    lines = "\n".join(sorted(symbols)) + "\n"
    if args.output:
        with open(args.output, "w") as f:
            f.write(lines)
        print(f"wrote {len(symbols)} symbols to {args.output}", file=sys.stderr)
    else:
        sys.stdout.write(lines)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
