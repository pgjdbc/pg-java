#!/usr/bin/env python3
#
# Curated test-file patching (the overlay). A handful of high-value pgjdbc test
# files are excluded only because a few of their methods reach pgjdbc internals
# (jdbc.PgConnection, core.BaseConnection, util.LazyCleaner, ...). Rather than
# lose the whole file, this script copies each curated file into an overlay
# source dir with ONLY those members removed; the init script then compiles the
# overlay copy instead of the original (the checkout is never modified). Every
# removal is reported, so a patched file shows up in the report as "ran N of M
# test methods" rather than silently passing as complete coverage.
#
# The spec model favors robustness across refs: imports and whole methods are
# dropped by NAME (located structurally, brace-balanced), with an exact-string
# replace list as the escape hatch. Like slim-support.py, every operation must
# match exactly once or the script fails loudly, so upstream drift surfaces as
# an error rather than a silent mis-patch. After patching, no reference to a
# blocked type may remain in executable code -- verified by a simple-name scan.
#
# The overlay doubles as the injection point for harness-OWNED tests: sources
# under --harness-tests (e.g. the driver-identity check, which proves inside the
# suite's own JVM that the compat uber-jar -- not a stray real pgjdbc -- is the
# driver under test) are copied into the overlay verbatim and compile and run
# with the rest of the suite.
#
# Usage:
#   patch-tests.py --test-root <checkout test srcDir> --out <overlay srcDir> \
#                  --json <patched-tests.json> [--harness-tests <srcDir>]
#
# Outputs: the overlay tree, plus a json report
#   {path: {"dropped_imports": [...], "dropped_methods": [...],
#           "tests_total": N, "tests_dropped": M}}
# stdout lists only the overlaid pgjdbc files (run.sh filters them from the
# exclude list); harness-owned additions are reported on stderr.

import argparse
import json
import os
import re
import sys

# --- The curated patch specs -----------------------------------------------------
#
# path (relative to the test root) -> {
#   "blocked":      simple names that must not remain in executable code,
#   "drop_imports": import FQNs to remove,
#   "drop_methods": method names to remove entirely (with annotations/javadoc),
#   "replace":      exact-string (old, new) pairs, each old occurring exactly once,
# }

TEST_PATCHES = {
    "org/postgresql/test/jdbc2/StatementTest.java": {
        "blocked": ["PgStatement", "LazyCleaner", "LazyCleanerImpl"],
        "drop_imports": [
            "org.postgresql.jdbc.PgStatement",
            "org.postgresql.util.LazyCleaner",
            "org.postgresql.util.LazyCleanerImpl",
        ],
        # shortQueryTimeout casts to PgStatement for setQueryTimeoutMs;
        # sideStatementFinalizers drives the LazyCleaner machinery directly.
        "drop_methods": ["shortQueryTimeout", "sideStatementFinalizers"],
    },
    "org/postgresql/test/jdbc2/PreparedStatementTest.java": {
        "blocked": ["PgConnection", "PgStatement"],
        "drop_imports": [
            "org.postgresql.jdbc.PgConnection",
            "org.postgresql.jdbc.PgStatement",
        ],
        # The three prepare-threshold tests count server-prepared statements via
        # the internal PgStatement/PgConnection surface. (Their private helper
        # getNumberOfServerPreparedStatements stays; it uses no blocked type.)
        "drop_methods": [
            "testBatchWithPrepareThreshold5",
            "testBatchWithPrepareThreshold0",
            "testSelectPrepareThreshold0AutoCommitFalseFetchSizeNonZero",
        ],
    },
    "org/postgresql/test/jdbc2/ConnectionTest.java": {
        "blocked": ["PGStream", "QueryExecutor", "PgConnection"],
        "drop_imports": [
            "org.postgresql.core.PGStream",
            "org.postgresql.core.QueryExecutor",
            "org.postgresql.jdbc.PgConnection",
        ],
        # warnings() calls PgConnection.addWarning (internal-only); pGStreamSettings
        # reaches through QueryExecutor into the PGStream socket settings.
        "drop_methods": ["warnings", "pGStreamSettings"],
    },
    "org/postgresql/test/jdbc2/CopyTest.java": {
        "blocked": ["PgConnection"],
        "drop_imports": ["org.postgresql.jdbc.PgConnection"],
        "drop_methods": [],
        # The lone internal use is an unwrap to the internal connection class where
        # the public PGConnection works identically (PGCopyOutputStream ctor).
        "replace": [
            (
                "new PGCopyOutputStream(proxyCon.unwrap(PgConnection.class), copySql)",
                "new PGCopyOutputStream(proxyCon.unwrap(PGConnection.class), copySql)",
            ),
        ],
    },
    "org/postgresql/test/jdbc2/TimestampTest.java": {
        "blocked": ["BaseConnection", "TimestampUtils"],
        "drop_imports": [
            "org.postgresql.core.BaseConnection",
            "org.postgresql.jdbc.TimestampUtils",
        ],
        # Both GetTimestamp tests parse expectations through the internal
        # TimestampUtils ((BaseConnection) con).getTimestampUtils().
        "drop_methods": ["testGetTimestampWTZ", "testGetTimestampWOTZ"],
    },
    "org/postgresql/test/jdbc4/jdbc41/GetObjectTest.java": {
        "blocked": ["BaseConnection"],
        "drop_imports": ["org.postgresql.core.BaseConnection"],
        "drop_methods": [],
        # All three hits are version probes; TestUtil.haveMinimumServerVersion is
        # the public equivalent (the slimmed support reimplements it over JDBC
        # metadata). The first anchor's trailing " ? " disambiguates it.
        "replace": [
            (
                "((BaseConnection) conn).haveMinimumServerVersion(ServerVersion.v9_2) ? ",
                "TestUtil.haveMinimumServerVersion(conn, ServerVersion.v9_2) ? ",
            ),
            (
                "if (!((BaseConnection) conn).haveMinimumServerVersion(ServerVersion.v9_2)) {",
                "if (!TestUtil.haveMinimumServerVersion(conn, ServerVersion.v9_2)) {",
            ),
            (
                "if (!((BaseConnection) conn).haveMinimumServerVersion(ServerVersion.v9_4)) {",
                "if (!TestUtil.haveMinimumServerVersion(conn, ServerVersion.v9_4)) {",
            ),
        ],
    },
    "org/postgresql/test/xa/XADataSourceTest.java": {
        "blocked": ["BaseConnection", "TransactionState"],
        "drop_imports": [
            "org.postgresql.core.BaseConnection",
            "org.postgresql.core.TransactionState",
        ],
        # transactionState(Connection) is the private probe into the internal
        # transaction status; these five tests are its only callers.
        "drop_methods": [
            "transactionState",
            "recover_withAutoCommitFalse_doesNotOpenTransaction",
            "recover_withUserTransactionInFlight_doesNotCommitUserWork",
            "recover_inFailedTransaction_failsWithRMERR",
            "commitPrepared_failsCleanlyOnDirtyConnection",
            "rollbackPrepared_failsCleanlyOnDirtyConnection",
        ],
    },
    "org/postgresql/test/jdbc4/IsValidTest.java": {
        "blocked": ["TransactionState"],
        "drop_imports": ["org.postgresql.core.TransactionState"],
        "drop_methods": [],
        # All three transaction-state tests wrap an isValid() assertion in a
        # TransactionState probe (TestUtil.getTransactionState/assertTransactionState,
        # both dropped from the slimmed TestUtil). The replaces strip only the probe
        # lines, keeping the isValid() coverage inside each transaction shape.
        # Each anchor is unique via its assertTransactionState message text.
        "replace": [
            (
                "    TransactionState initialTransactionState = TestUtil.getTransactionState(con);\n"
                '    assertTrue(con.isValid(0), "Connection should be valid");\n'
                '    TestUtil.assertTransactionState("Transaction state should not be modified by'
                ' non-transactional Connection.isValid(...)", con, initialTransactionState);\n',
                "    // Harness patch-tests: removed TransactionState probe (non-shipped pgjdbc internal).\n"
                '    assertTrue(con.isValid(0), "Connection should be valid");\n',
            ),
            (
                "    TransactionState transactionState = TestUtil.getTransactionState(con);\n"
                '    assertTrue(con.isValid(0), "Connection should be valid");\n'
                '    TestUtil.assertTransactionState("Transaction state should not be modified by'
                ' Connection.isValid(...) within an empty transaction", con, transactionState);\n',
                "    // Harness patch-tests: removed TransactionState probe (non-shipped pgjdbc internal).\n"
                '    assertTrue(con.isValid(0), "Connection should be valid");\n',
            ),
            (
                "    TransactionState transactionState = TestUtil.getTransactionState(con);\n"
                '    assertTrue(con.isValid(0), "Connection should be valid");\n'
                '    TestUtil.assertTransactionState("Transaction state should not be modified by'
                ' Connection.isValid(...) within a non-empty transaction", con, transactionState);\n',
                "    // Harness patch-tests: removed TransactionState probe (non-shipped pgjdbc internal).\n"
                '    assertTrue(con.isValid(0), "Connection should be valid");\n',
            ),
        ],
    },
    "org/postgresql/test/jdbc4/ArrayTest.java": {
        "blocked": ["PgConnection"],
        "drop_imports": ["org.postgresql.jdbc.PgConnection"],
        "drop_methods": [],
        # The lone internal use (testCreateArrayOfBool) unwraps to the internal class
        # only to reach createArrayOf(String, Object) for a primitive boolean[]; the
        # public PGConnection declares the same method. Fully qualified to avoid
        # having to add an import.
        "replace": [
            (
                "conn.unwrap(PgConnection.class)",
                "conn.unwrap(org.postgresql.PGConnection.class)",
            ),
        ],
    },
    "org/postgresql/test/jdbc2/DriverTest.java": {
        "blocked": ["PGEnvironment", "PGPropertyUtil"],
        "drop_imports": [
            "org.postgresql.PGEnvironment",
            "org.postgresql.util.PGPropertyUtil",
        ],
        # badUrlsTest exercises a bad service name against a PGEnvironment-selected
        # service file; connectService (already @Disabled) and connectPassword01..04
        # drive pg_service.conf/.pgpass resolution through PGEnvironment. The URL
        # acceptance/parsing tests (acceptsURL, rejectsBadUrls) are kept via the
        # replaces below. Leftover unused imports are harmless to javac.
        "drop_methods": [
            "badUrlsTest",
            "connectService",
            "connectPassword01",
            "connectPassword02",
            "connectPassword03",
            "connectPassword04",
        ],
        "replace": [
            # acceptsURL: excise only the service-syntax block (it points
            # PGEnvironment.ORG_POSTGRESQL_PGSERVICEFILE at a classpath service
            # file); the plain and failover URL checks around it are kept.
            (
                '    // tests for service syntax\n'
                '    URL urlFileProps = getClass().getResource("/pg_service/pgservicefileProps.conf");\n'
                '    assertNotNull(urlFileProps);\n'
                '    Resources.with(\n'
                '        new SystemProperties(PGEnvironment.ORG_POSTGRESQL_PGSERVICEFILE.getName(), urlFileProps.getFile())\n'
                '    ).execute(() -> {\n'
                '      // correct cases\n'
                '      verifyUrl(drv, "jdbc:postgresql://?service=driverTestService1", "test-host1", "5444", "testdb1");\n'
                '      verifyUrl(drv, "jdbc:postgresql://?service=driverTestService1&host=other-host", "other-host", "5444", "testdb1");\n'
                '      verifyUrl(drv, "jdbc:postgresql:///?service=driverTestService1", "test-host1", "5444", "testdb1");\n'
                '      verifyUrl(drv, "jdbc:postgresql:///?service=driverTestService1&port=3333&dbname=other-db", "test-host1", "3333", "other-db");\n'
                '      verifyUrl(drv, "jdbc:postgresql://localhost:5432/test?service=driverTestService1", "localhost", "5432", "test");\n'
                '      verifyUrl(drv, "jdbc:postgresql://localhost:5432/test?port=7777&dbname=other-db&service=driverTestService1", "localhost", "7777", "other-db");\n'
                '      verifyUrl(drv, "jdbc:postgresql://[::1]:5740/?service=driverTestService1", "[::1]", "5740", "testdb1");\n'
                '      verifyUrl(drv, "jdbc:postgresql://:5740/?service=driverTestService1", "localhost", "5740", "testdb1");\n'
                '      verifyUrl(drv, "jdbc:postgresql://[::1]/?service=driverTestService1", "[::1]", "5432", "testdb1");\n'
                '      verifyUrl(drv, "jdbc:postgresql://localhost/?service=driverTestService2", "localhost", "5432", "testdb1");\n'
                '    });\n',
                '    // Harness patch-tests: removed service-syntax URL checks (PGEnvironment is a\n'
                '    // non-shipped pgjdbc internal).\n',
            ),
            # rejectsBadUrls only names PGPropertyUtil to silence its logger; the
            # test body has no service-file dependency, so just trim the annotation.
            (
                "@DisableLogger({Driver.class, PGPropertyUtil.class})",
                "@DisableLogger(Driver.class)",
            ),
        ],
    },
    # NOT curated: jdbc2/optional/CaseOptimiserDataSourceTest -- besides BaseConnection
    # it also imports the legacy org.postgresql.jdbc2.optional package's ancestors in
    # spirit: its BaseConnection.isColumnSanitiserDisabled() assertion has no public
    # equivalent. One test method is not worth the stretch; it stays excluded.
}


def fail(msg):
    raise SystemExit(f"patch-tests: {msg}")


def drop_import(text, fqn, rel):
    """Removes `import <fqn>;` (or import static <fqn>...), which must exist."""
    pattern = re.compile(r"^import\s+(?:static\s+)?" + re.escape(fqn) + r"(?:\.[\w*]+)?\s*;\n", re.MULTILINE)
    matches = pattern.findall(text)
    if len(matches) == 0:
        fail(f"{rel}: import to drop not found: {fqn}")
    return pattern.sub("", text)


def find_method_span(text, name, rel):
    """
    Locates the full span of the method named `name`: from the start of its
    leading javadoc/annotations to its closing brace. Must match exactly once.
    """
    # A method declaration line: indentation, modifiers/return type soup, the
    # name, then an argument list opening on the same line.
    decl = re.compile(r"^([ \t]+)(?:[\w<>\[\],.@ ]*?\b" + re.escape(name) + r")\s*\(", re.MULTILINE)
    starts = []
    for m in decl.finditer(text):
        # Skip call sites: a declaration line begins with modifiers or a type,
        # not with a dot-qualified expression, and ends the statement with '{'.
        brace = text.find("{", m.end())
        semi = text.find(";", m.end())
        if brace == -1 or (semi != -1 and semi < brace):
            continue  # abstract/interface or a call statement
        line_start = text.rfind("\n", 0, m.start()) + 1
        line = text[line_start:m.start() + len(m.group(0))]
        if "." in line.split(name)[0]:
            continue  # qualified call, not a declaration
        starts.append((line_start, brace))
    if len(starts) != 1:
        fail(f"{rel}: method to drop matched {len(starts)} declarations (expected 1): {name}")
    line_start, brace = starts[0]

    # Extend backwards over contiguous annotation/javadoc/comment lines.
    span_start = line_start
    while True:
        prev_end = span_start - 1
        prev_start = text.rfind("\n", 0, prev_end) + 1
        prev = text[prev_start:prev_end].strip()
        if prev.startswith("@") or prev.startswith("*") or prev.startswith("/*") or prev.startswith("//"):
            span_start = prev_start
        else:
            break

    # Walk forward to the balancing close brace.
    depth = 0
    i = brace
    while i < len(text):
        c = text[i]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                end = text.find("\n", i) + 1
                return span_start, end
        elif c == '"':
            i += 1
            while i < len(text) and text[i] != '"':
                if text[i] == "\\":
                    i += 1
                i += 1
        elif c == "'":
            i += 1
            while i < len(text) and text[i] != "'":
                if text[i] == "\\":
                    i += 1
                i += 1
        elif c == "/" and i + 1 < len(text) and text[i + 1] == "/":
            i = text.find("\n", i)
        elif c == "/" and i + 1 < len(text) and text[i + 1] == "*":
            i = text.find("*/", i) + 1
        i += 1
    fail(f"{rel}: unbalanced braces while dropping method {name}")


def strip_comments(text):
    """Removes comments and string literals, leaving executable code for the reference scan."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.DOTALL)
    text = re.sub(r"//[^\n]*", "", text)
    text = re.sub(r'"(?:\\.|[^"\\])*"', '""', text)
    return text


def apply_spec(rel, text, spec):
    for fqn in spec.get("drop_imports", []):
        text = drop_import(text, fqn, rel)
    dropped = []
    for name in spec.get("drop_methods", []):
        start, end = find_method_span(text, name, rel)
        text = (
            text[:start]
            + f"  // Harness patch-tests: dropped {name} (uses a non-shipped pgjdbc internal).\n"
            + text[end:]
        )
        dropped.append(name)
    for old, new in spec.get("replace", []):
        n = text.count(old)
        if n != 1:
            snippet = old.strip().splitlines()[0][:80]
            fail(f"{rel}: replace anchor not unique (found {n}, expected 1):\n    {snippet}")
        text = text.replace(old, new)

    # Nothing blocked may survive in executable code.
    scan = strip_comments(text)
    for simple in spec.get("blocked", []):
        if re.search(r"\b" + re.escape(simple) + r"\b", scan):
            line = next(
                (ln.strip() for ln in scan.splitlines() if re.search(r"\b" + re.escape(simple) + r"\b", ln)), "")
            fail(f"{rel}: blocked type {simple} still referenced after patching: {line}")
    return text, dropped


def copy_harness_tests(harness_root, out):
    """Copies harness-owned test sources into the overlay verbatim."""
    copied = []
    for dirpath, _dirs, files in os.walk(harness_root):
        for f in files:
            if not f.endswith(".java"):
                continue
            src = os.path.join(dirpath, f)
            rel = os.path.relpath(src, harness_root).replace(os.sep, "/")
            dst = os.path.join(out, rel)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            with open(src, encoding="utf-8") as fh:
                text = fh.read()
            with open(dst, "w", encoding="utf-8") as fh:
                fh.write(text)
            copied.append(rel)
    return copied


def main(argv):
    ap = argparse.ArgumentParser(description="Derive the patched-test overlay.")
    ap.add_argument("--test-root", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--json", required=True)
    ap.add_argument("--harness-tests", default=None,
                    help="srcDir of harness-owned test sources copied verbatim into the overlay")
    args = ap.parse_args(argv)

    report = {}
    for rel, spec in sorted(TEST_PATCHES.items()):
        src = os.path.join(args.test_root, rel)
        if not os.path.isfile(src):
            fail(f"curated file not found in checkout (layout drifted?): {rel}")
        with open(src, encoding="utf-8") as fh:
            original = fh.read()
        tests_before = len(re.findall(r"@Test\b", original))
        patched, dropped = apply_spec(rel, original, spec)
        tests_after = len(re.findall(r"@Test\b", patched))
        dst = os.path.join(args.out, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        with open(dst, "w", encoding="utf-8") as fh:
            fh.write(patched)
        report[rel] = {
            "dropped_imports": spec.get("drop_imports", []),
            "dropped_methods": dropped,
            "tests_total": tests_before,
            "tests_dropped": tests_before - tests_after,
        }

    with open(args.json, "w") as fh:
        json.dump(report, fh, indent=2)

    harness_tests = []
    if args.harness_tests:
        if not os.path.isdir(args.harness_tests):
            fail(f"harness-tests dir not found: {args.harness_tests}")
        harness_tests = copy_harness_tests(args.harness_tests, args.out)
        if not harness_tests:
            fail(f"harness-tests dir has no .java sources: {args.harness_tests}")

    print(f"patched-test overlay -> {args.out}", file=sys.stderr)
    for rel in harness_tests:
        print(f"    + harness-owned test: {rel}", file=sys.stderr)
    for rel, info in report.items():
        print(
            f"    {rel}: dropped {info['tests_dropped']}/{info['tests_total']} test method(s)"
            f" ({len(info['dropped_methods'])} member(s) removed)",
            file=sys.stderr,
        )
    # stdout: the overlaid relative paths, for run.sh to filter from the exclude list.
    for rel in report:
        print(rel)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
