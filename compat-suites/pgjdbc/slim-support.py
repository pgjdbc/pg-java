#!/usr/bin/env python3
#
# T5a: derive a slimmed copy of pgjdbc's shared test-support from the checkout.
#
# pgjdbc's shared test support (TestUtil, BaseTest4, the server-version condition
# classes, annotations, tags) is the compile floor for the whole suite: nearly
# every test depends on it, and it imports internal org.postgresql types we do
# not ship (core.ServerVersion, core.BaseConnection, jdbc.PgConnection, ...). Left
# as-is it does not compile against our compat uber-jar, so ZERO tests run.
#
# Rather than grow the shipped compat surface just so the harness compiles, this
# script produces a slimmed support tree: the checkout's real support files with
# only their few internal-referencing methods neutralized to the public surface
# (JDBC metadata + parameter statuses + SHOW), the transaction-state helpers
# dropped, and the trivial internal utilities (ResourceLock, URLCoder, FileUtils,
# Nullness) copied in from the checkout's own main source. See
# docs/plans/test-vs-pgjdbc.md ("Decision: replace testkit's shared support").
#
# The bulk of each file is copied VERBATIM from the checkout, so the support
# auto-tracks upstream drift; we maintain only the small neutralization patch
# below. Patches are applied strictly -- every `old` snippet must occur exactly
# once, else the script fails loudly so upstream drift surfaces as an error
# rather than silently mis-slimming.
#
# Usage:
#   slim-support.py --support-root <testkit-or-testFixtures srcDir> \
#                   --main-root <pgjdbc main srcDir> --out <slim srcDir> \
#                   [--symbols provided.txt]
#
# Output: a self-contained source tree under --out that compiles against the
# compat uber-jar (plus JUnit + checker-qual), reproducing TestUtil's public
# signatures so pgjdbc's own (unmodified) test files still compile against it.

import argparse
import os
import shutil
import sys

# --- trivial internal utilities copied verbatim from the checkout's main tree --
#
# Self-contained (only JDK + checkerframework imports), carry no client value, and
# are not shipped by compat. Copied in as test-support source so the support files
# that use them compile unchanged. Paths are relative to the pgjdbc main srcDir.
TRIVIAL_UTILS = [
    "org/postgresql/jdbc/ResourceLock.java",
    "org/postgresql/util/URLCoder.java",
    "org/postgresql/util/internal/FileUtils.java",
    "org/postgresql/util/internal/Nullness.java",
]

# --- neutralization patches, keyed by path relative to the support root ---------
#
# Each value is a list of (old, new) exact-string replacements. `old` must occur
# exactly once in the file. Dropped methods are replaced with a marker comment so
# the reason is visible in the slimmed source.

_DROP_INTERNAL_IMPORTS_TESTUTIL = (
    "import org.postgresql.core.BaseConnection;\n"
    "import org.postgresql.core.ServerVersion;\n"
    "import org.postgresql.core.TransactionState;\n"
    "import org.postgresql.core.Version;\n"
    "import org.postgresql.jdbc.PgConnection;\n"
)

PATCHES = {
    "org/postgresql/test/TestUtil.java": [
        # Drop imports of the non-shipped internals we neutralize away. Keep the
        # trivial utils (ResourceLock, URLCoder, FileUtils) -- provided as source.
        (_DROP_INTERNAL_IMPORTS_TESTUTIL, ""),
        # haveMinimumServerVersion(int): reimplement via public JDBC metadata.
        (
            """  public static boolean haveMinimumServerVersion(Connection con, int version) throws SQLException {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    if (con instanceof PgConnection) {
      return ((PgConnection) con).haveMinimumServerVersion(version);
    }
    return false;
  }""",
            """  public static boolean haveMinimumServerVersion(Connection con, int version) throws SQLException {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    // Harness slim-support: reimplemented against public JDBC metadata instead of
    // org.postgresql.jdbc.PgConnection.haveMinimumServerVersion(int). pgjdbc encodes a
    // server version as major*10000 + minor*100 + patch (<10) or major*10000 + patch (>=10).
    java.sql.DatabaseMetaData md = con.getMetaData();
    int major = md.getDatabaseMajorVersion();
    int minor = md.getDatabaseMinorVersion();
    int actual = major >= 10 ? major * 10000 + minor : major * 10000 + minor * 100;
    return actual >= version;
  }""",
        ),
        # haveMinimumServerVersion(Version) + assumeHaveMinimumServerVersion(Version):
        # drop -- their Version parameter is non-shipped and every caller imports it.
        (
            """  public static boolean haveMinimumServerVersion(Connection con, Version version)
      throws SQLException {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    if (con instanceof PgConnection) {
      return ((PgConnection) con).haveMinimumServerVersion(version);
    }
    return false;
  }

  public static void assumeHaveMinimumServerVersion(Version version)
      throws SQLException {
    try (Connection conn = openPrivilegedDB()) {
      assumeTrue(TestUtil.haveMinimumServerVersion(conn, version));
    }
  }""",
            """  // Harness slim-support: dropped haveMinimumServerVersion(Connection, Version) and
  // assumeHaveMinimumServerVersion(Version). Their org.postgresql.core.Version parameter
  // is a non-shipped internal, and every test file that calls them imports Version itself,
  // so the classifier already excludes those files -- zero coverage cost.""",
        ),
        # haveIntegerDateTimes: reimplement via the public integer_datetimes status.
        (
            """  public static boolean haveIntegerDateTimes(Connection con) {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    if (con instanceof PgConnection) {
      return ((PgConnection) con).getQueryExecutor().getIntegerDateTimes();
    }
    return false;
  }""",
            """  public static boolean haveIntegerDateTimes(Connection con) {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    // Harness slim-support: reimplemented via the public integer_datetimes parameter status
    // instead of PgConnection.getQueryExecutor().getIntegerDateTimes(). Always on since PG 10.
    if (con instanceof PGConnection) {
      return !"off".equals(((PGConnection) con).getParameterStatus("integer_datetimes"));
    }
    return false;
  }""",
        ),
        # escapeString: reimplement via standard_conforming_strings + manual escaping.
        (
            """  public static String escapeString(Connection con, String value) throws SQLException {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    if (con instanceof PgConnection) {
      return ((PgConnection) con).escapeString(value);
    }
    return value;
  }""",
            """  public static String escapeString(Connection con, String value) throws SQLException {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    // Harness slim-support: reimplemented against the public standard_conforming_strings
    // parameter status instead of PgConnection.escapeString(String). Doubles embedded single
    // quotes (and backslashes when standard_conforming_strings is off).
    boolean scs = getStandardConformingStrings(con);
    StringBuilder sb = new StringBuilder(value.length() + 8);
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '\\'') {
        sb.append("''");
      } else if (c == '\\\\' && !scs) {
        sb.append("\\\\\\\\");
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }""",
        ),
        # getStandardConformingStrings: reimplement via the public parameter status.
        (
            """  public static boolean getStandardConformingStrings(Connection con) {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    if (con instanceof PgConnection) {
      return ((PgConnection) con).getStandardConformingStrings();
    }
    return false;
  }""",
            """  public static boolean getStandardConformingStrings(Connection con) {
    if (con == null) {
      throw new NullPointerException("Connection is null");
    }
    // Harness slim-support: reimplemented via the public standard_conforming_strings
    // parameter status instead of PgConnection.getStandardConformingStrings().
    if (con instanceof PGConnection) {
      return "on".equals(((PGConnection) con).getParameterStatus("standard_conforming_strings"));
    }
    return false;
  }""",
        ),
        # assertTransactionState: drop (TransactionState is non-shipped; callers import it).
        (
            """  public static void assertTransactionState(String message, Connection con, TransactionState expected) {
    TransactionState actual = TestUtil.getTransactionState(con);
    assertEquals(expected, actual, message);
  }""",
            """  // Harness slim-support: dropped assertTransactionState(String, Connection, TransactionState);
  // TransactionState is a non-shipped internal and all callers import it (already excluded).""",
        ),
        # getTransactionState: drop (uses BaseConnection.getTransactionState()).
        (
            """  public static TransactionState getTransactionState(Connection conn) {
    return ((BaseConnection) conn).getTransactionState();
  }""",
            """  // Harness slim-support: dropped getTransactionState(Connection); it relies on
  // org.postgresql.core.BaseConnection/TransactionState, both non-shipped internals.""",
        ),
        # Internal ServerVersion constants used inside TestUtil -> int versionNums.
        (
            "haveMinimumServerVersion(con, ServerVersion.v9_1)",
            "haveMinimumServerVersion(con, 90100)",
        ),
        (
            "haveMinimumServerVersion(connection, ServerVersion.v9_5)",
            "haveMinimumServerVersion(connection, 90500)",
        ),
        (
            "haveMinimumServerVersion(conn, ServerVersion.v9_2)",
            "haveMinimumServerVersion(conn, 90200)",
        ),
    ],
    "org/postgresql/test/jdbc2/BaseTest4.java": [
        (
            "import org.postgresql.core.BaseConnection;\n"
            "import org.postgresql.core.Oid;\n"
            "import org.postgresql.core.Version;\n"
            "import org.postgresql.jdbc.PreferQueryMode;\n",
            "",
        ),
        ("import org.postgresql.util.internal.Nullness;\n", ""),
        ("  protected @Nullable PreferQueryMode preferQueryMode;\n", ""),
        (
            """    if (preferQueryMode != null) {
      PGProperty.PREFER_QUERY_MODE.set(props, preferQueryMode.value());
    }
""",
            "",
        ),
        (
            "    PGProperty.BINARY_TRANSFER_ENABLE.set(props, Oid.BOOL);",
            "    // Harness slim-support: Oid.BOOL (non-shipped org.postgresql.core.Oid) inlined as 16.\n"
            "    PGProperty.BINARY_TRANSFER_ENABLE.set(props, 16);",
        ),
        (
            """  public final void setPreferQueryMode(PreferQueryMode preferQueryMode) {
    this.preferQueryMode = preferQueryMode;
  }
""",
            "  // Harness slim-support: dropped setPreferQueryMode(PreferQueryMode); PreferQueryMode is a\n"
            "  // non-shipped internal and every caller imports it (already excluded).\n",
        ),
        (
            """    con = TestUtil.openDB(props);
    PGConnection pg = con.unwrap(PGConnection.class);
    preferQueryMode = pg == null ? PreferQueryMode.EXTENDED : pg.getPreferQueryMode();
  }""",
            """    con = TestUtil.openDB(props);
  }""",
        ),
        (
            """  public static void assumeCallableStatementsSupported(Connection con) throws SQLException {
    PreferQueryMode preferQueryMode = con.unwrap(PGConnection.class).getPreferQueryMode();
    assumeTrue(preferQueryMode != PreferQueryMode.SIMPLE, "callable statements are not fully supported in simple protocol execution mode");
  }""",
            """  public static void assumeCallableStatementsSupported(Connection con) throws SQLException {
    // Harness slim-support: query mode is not introspectable via the public API
    // (PGConnection.getPreferQueryMode() is non-shipped). The default mode is extended,
    // which supports callable statements, so assume supported.
    assumeTrue(true, "callable statements assumed supported (query mode not introspectable via public API)");
  }""",
        ),
        (
            """  public void assumeCallableStatementsSupported() {
    assumeTrue(preferQueryMode != PreferQueryMode.SIMPLE, "callable statements are not fully supported in simple protocol execution mode");
  }""",
            """  public void assumeCallableStatementsSupported() {
    assumeTrue(true, "callable statements assumed supported (query mode not introspectable via public API)");
  }""",
        ),
        (
            """  public void assumeBinaryModeForce() {
    assumeTrue(binaryMode == BinaryMode.FORCE);
    assumeTrue(preferQueryMode != PreferQueryMode.SIMPLE);
  }""",
            """  public void assumeBinaryModeForce() {
    assumeTrue(binaryMode == BinaryMode.FORCE);
  }""",
        ),
        (
            """  public void assumeNotSimpleQueryMode() {
    assumeTrue(preferQueryMode != PreferQueryMode.SIMPLE);
  }""",
            """  public void assumeNotSimpleQueryMode() {
    // Harness slim-support: query mode not introspectable via the public API; default is
    // extended (not simple), so this assumption holds.
    assumeTrue(true);
  }""",
        ),
        (
            """  /**
   * Shorthand for {@code Assume.assumeTrue(TestUtil.haveMinimumServerVersion(conn, version)}.
   */
  public void assumeMinimumServerVersion(String message, Version version) throws SQLException {
    Connection con = Nullness.castNonNull(this.con, "connection");
    assumeTrue(TestUtil.haveMinimumServerVersion(con, version), message);
  }

  /**
   * Shorthand for {@code Assume.assumeTrue(TestUtil.haveMinimumServerVersion(conn, version)}.
   */
  public void assumeMinimumServerVersion(Version version) throws SQLException {
    Connection con = Nullness.castNonNull(this.con, "connection");
    assumeTrue(TestUtil.haveMinimumServerVersion(con, version));
  }""",
            """  // Harness slim-support: dropped assumeMinimumServerVersion(String, Version) and
  // assumeMinimumServerVersion(Version); the org.postgresql.core.Version parameter is a
  // non-shipped internal and every caller imports it (already excluded).""",
        ),
        (
            """  protected void assertBinaryForReceive(int oid, boolean expected, Supplier<String> message) throws SQLException {
    Connection con = Nullness.castNonNull(this.con, "connection");
    assertEquals(
        expected,
        con.unwrap(BaseConnection.class).getQueryExecutor().useBinaryForReceive(oid),
        () -> message.get() + ", useBinaryForReceive(oid=" + oid + ")");
  }

  protected void assertBinaryForSend(int oid, boolean expected, Supplier<String> message) throws SQLException {
    Connection con = Nullness.castNonNull(this.con, "connection");
    assertEquals(
        expected,
        con.unwrap(BaseConnection.class).getQueryExecutor().useBinaryForSend(oid),
        () -> message.get() + ", useBinaryForSend(oid=" + oid + ")");
  }""",
            """  // Harness slim-support: dropped assertBinaryForReceive/assertBinaryForSend; they reach
  // org.postgresql.core.BaseConnection.getQueryExecutor() (non-shipped internal). Test files
  // that call them are caught by the compile-and-exclude loop (T6).""",
        ),
    ],
    "org/postgresql/test/impl/BaseServerVersionRangeCondition.java": [
        (
            "import org.postgresql.core.ServerVersion;\n"
            "import org.postgresql.core.Version;\n",
            "",
        ),
        (
            """  protected static Version getServerVersion(ExtensionContext context) {
    // Use the root store so the version is computed once per entire test run
    ExtensionContext.Store store = context.getRoot().getStore(NAMESPACE);
    return store.getOrComputeIfAbsent(
        STORE_KEY,
        key -> computeServerVersionNum(),
        Version.class
    );
  }

  private static Version computeServerVersionNum() {
    try (Connection con = TestUtil.openDB()) {
      String dbVersionNumber = con.getMetaData().getDatabaseProductVersion();
      return ServerVersion.from(dbVersionNumber);
    } catch (Exception e) {
      throw new IllegalStateException("No available open connection", e);
    }
  }

  protected static @Nullable Version getVersion(AnnotatedElement element, String name, String value) {
    if (value == null || value.equals("")) {
      return null;
    }
    Version version = ServerVersion.from(value);
    if (version.getVersionNum() <= 0) {
      throw new IllegalArgumentException(
        "Server " + name + " version " + value + " is not valid for " + element);
    }
    return version;
  }

  protected static boolean matchesVersionRange(Version actualVersion, @Nullable Version lt, @Nullable Version lte, @Nullable Version gte, @Nullable Version gt) {
    if (lt == null && lte == null && gt == null && gte == null) {
      throw new IllegalArgumentException("At least one version predicate must be populated");
    }
    if (lt != null && lte != null) {
      throw new IllegalArgumentException("Both less than and less than or equal cannot be populated");
    }
    if (gt != null && gte != null) {
      throw new IllegalArgumentException("Both greater than and greater than or equal cannot be populated");
    }
    int actualVersionNum = actualVersion.getVersionNum();
    return (lt == null || actualVersionNum < lt.getVersionNum())
        && (lte == null || actualVersionNum <= lte.getVersionNum())
        && (gt == null || actualVersionNum > gt.getVersionNum())
        && (gte == null || actualVersionNum >= gte.getVersionNum());
  }""",
            """  // Harness slim-support: server versions are represented as their pgjdbc versionNum
  // (an int, via parseVersionNum below) instead of the non-shipped
  // org.postgresql.core.ServerVersion/Version types.
  protected static Integer getServerVersion(ExtensionContext context) {
    // Use the root store so the version is computed once per entire test run
    ExtensionContext.Store store = context.getRoot().getStore(NAMESPACE);
    return store.getOrComputeIfAbsent(
        STORE_KEY,
        key -> computeServerVersionNum(),
        Integer.class
    );
  }

  private static Integer computeServerVersionNum() {
    try (Connection con = TestUtil.openDB()) {
      String dbVersionNumber = con.getMetaData().getDatabaseProductVersion();
      return parseVersionNum(dbVersionNumber);
    } catch (Exception e) {
      throw new IllegalStateException("No available open connection", e);
    }
  }

  /**
   * Parse a PostgreSQL version string into pgjdbc's versionNum encoding, mirroring
   * org.postgresql.core.ServerVersion.from closely enough for range gating.
   */
  private static Integer parseVersionNum(String version) {
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("(\\\\d+)(?:\\\\.(\\\\d+))?(?:\\\\.(\\\\d+))?").matcher(version.trim());
    if (!m.lookingAt()) {
      return 0;
    }
    int major = Integer.parseInt(m.group(1));
    int second = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
    int third = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
    // PostgreSQL 10+ dropped the minor component: "10.5" means major 10, patch 5.
    if (major >= 10) {
      return major * 10000 + second;
    }
    return major * 10000 + second * 100 + third;
  }

  protected static @Nullable Integer getVersion(AnnotatedElement element, String name, String value) {
    if (value == null || value.equals("")) {
      return null;
    }
    Integer version = parseVersionNum(value);
    if (version <= 0) {
      throw new IllegalArgumentException(
        "Server " + name + " version " + value + " is not valid for " + element);
    }
    return version;
  }

  protected static boolean matchesVersionRange(int actualVersion, @Nullable Integer lt, @Nullable Integer lte, @Nullable Integer gte, @Nullable Integer gt) {
    if (lt == null && lte == null && gt == null && gte == null) {
      throw new IllegalArgumentException("At least one version predicate must be populated");
    }
    if (lt != null && lte != null) {
      throw new IllegalArgumentException("Both less than and less than or equal cannot be populated");
    }
    if (gt != null && gte != null) {
      throw new IllegalArgumentException("Both greater than and greater than or equal cannot be populated");
    }
    int actualVersionNum = actualVersion;
    return (lt == null || actualVersionNum < lt)
        && (lte == null || actualVersionNum <= lte)
        && (gt == null || actualVersionNum > gt)
        && (gte == null || actualVersionNum >= gte);
  }""",
        ),
    ],
    "org/postgresql/test/impl/EnabledForServerVersionRangeCondition.java": [
        ("import org.postgresql.core.Version;\n", ""),
        (
            """    Version actualVersion = getServerVersion(context);

    Version lt = getVersion(element, "lt", annotation.lt());
    Version lte = getVersion(element, "lte", annotation.lte());
    Version gte = getVersion(element, "gte", annotation.gte());
    Version gt = getVersion(element, "gt", annotation.gt());""",
            """    int actualVersion = getServerVersion(context);

    Integer lt = getVersion(element, "lt", annotation.lt());
    Integer lte = getVersion(element, "lte", annotation.lte());
    Integer gte = getVersion(element, "gte", annotation.gte());
    Integer gt = getVersion(element, "gt", annotation.gt());""",
        ),
    ],
    "org/postgresql/test/impl/DisabledForServerVersionRangeCondition.java": [
        ("import org.postgresql.core.Version;\n", ""),
        (
            """    Version actualVersion = getServerVersion(context);

    Version lt = getVersion(element, "lt", annotation.lt());
    Version lte = getVersion(element, "lte", annotation.lte());
    Version gte = getVersion(element, "gte", annotation.gte());
    Version gt = getVersion(element, "gt", annotation.gt());""",
            """    int actualVersion = getServerVersion(context);

    Integer lt = getVersion(element, "lt", annotation.lt());
    Integer lte = getVersion(element, "lte", annotation.lte());
    Integer gte = getVersion(element, "gte", annotation.gte());
    Integer gt = getVersion(element, "gt", annotation.gt());""",
        ),
    ],
}


def apply_patches(rel, text):
    """Apply this file's patch list strictly; each `old` must occur exactly once."""
    for old, new in PATCHES.get(rel, []):
        n = text.count(old)
        if n != 1:
            snippet = old.strip().splitlines()[0][:80]
            raise SystemExit(
                f"slim-support: patch anchor not unique in {rel} (found {n}, expected 1):\n"
                f"    {snippet}\n"
                "Upstream test-support likely drifted; update slim-support.py PATCHES."
            )
        text = text.replace(old, new)
    return text


def copy_support(support_root, out):
    """Copy the whole support tree to out, applying patches to the known files."""
    patched = []
    for dirpath, _dirs, files in os.walk(support_root):
        for f in files:
            src = os.path.join(dirpath, f)
            rel = os.path.relpath(src, support_root).replace(os.sep, "/")
            dst = os.path.join(out, rel)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            if f.endswith(".java") and rel in PATCHES:
                with open(src, encoding="utf-8") as fh:
                    text = fh.read()
                text = apply_patches(rel, text)
                with open(dst, "w", encoding="utf-8") as fh:
                    fh.write(text)
                patched.append(rel)
            else:
                shutil.copy2(src, dst)
    return patched


def copy_trivial_utils(main_root, out):
    """Copy the self-contained internal utilities from the checkout's main tree."""
    copied, missing = [], []
    for rel in TRIVIAL_UTILS:
        src = os.path.join(main_root, rel)
        if not os.path.isfile(src):
            missing.append(rel)
            continue
        dst = os.path.join(out, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.copy2(src, dst)
        copied.append(rel)
    return copied, missing


def main(argv):
    ap = argparse.ArgumentParser(description="Derive a slimmed pgjdbc test-support tree.")
    ap.add_argument("--support-root", required=True, help="checkout's shared test-support srcDir")
    ap.add_argument("--main-root", required=True, help="checkout's pgjdbc main srcDir (for trivial utils)")
    ap.add_argument("--out", required=True, help="output srcDir for the slimmed support")
    args = ap.parse_args(argv)

    if not os.path.isdir(args.support_root):
        print(f"error: support root not found: {args.support_root}", file=sys.stderr)
        return 1
    if not os.path.isdir(args.main_root):
        print(f"error: main root not found: {args.main_root}", file=sys.stderr)
        return 1

    if os.path.exists(args.out):
        shutil.rmtree(args.out)
    os.makedirs(args.out)

    patched = copy_support(args.support_root, args.out)
    copied, missing = copy_trivial_utils(args.main_root, args.out)

    # Every file we have a patch for must exist in the checkout, else the layout
    # drifted and the neutralization silently did nothing.
    for rel in PATCHES:
        if rel not in patched:
            print(f"error: expected support file not found in checkout: {rel}", file=sys.stderr)
            return 1
    if missing:
        print(f"error: trivial utilities not found under {args.main_root}: {missing}", file=sys.stderr)
        return 1

    print(f"slimmed support -> {args.out}", file=sys.stderr)
    print(f"  neutralized {len(patched)} support file(s):", file=sys.stderr)
    for rel in patched:
        print(f"    {rel}", file=sys.stderr)
    print(f"  copied {len(copied)} trivial internal utility file(s)", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
