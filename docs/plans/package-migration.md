# Plan: migrate the Java package root to `org.postgresql.*`

Status: **executed and landed 2026-07-25** as ADR-0022, in the commit series this
document describes. Kept as the migration's record: the naming rationale, the
rehearsal, and the tooling pitfalls remain the reference for anyone reading the
rename commits later.
Target ADR number if accepted: **ADR-0022** (highest existing is ADR-0021).

Moving the package root is a one-way door: it breaks every import in every
downstream consumer exactly once, and the names chosen are permanent. This
document exists so the naming is settled *before* any file moves.

## 1. Why now

The project is at `0.1.0-SNAPSHOT` with no published artifact and no external
consumers. Every cost of this migration (downstream import churn, stale docs,
muscle memory) grows monotonically with adoption and becomes effectively
unpayable after 1.0 and the ADR-0020 API lockdown (N7.3). Now is the cheapest
this will ever be.

Scope of the churn today: **625 files** contain `com.jackdb`, **2263**
occurrences of `com.jackdb.pgjava`, across **667** Java files plus poms,
`module-info.java`, service files, GraalVM metadata, CI, scripts, and docs.

## 2. The hard constraint: we already occupy `org.postgresql`

This is the finding that drives every naming decision below.

`pg-java-pgjdbc-compat` deliberately ships pgjdbc's own package names, and real
pgjdbc (42.7.13, verified from the jar in the local repo) occupies 33 packages.
The overlap with a naive "rename `com.jackdb.pgjava.X` to `org.postgresql.X`" is
head-on:

| naive target | already owned by pgjdbc | already exported by our compat module |
| --- | --- | --- |
| `org.postgresql.core` | yes (`QueryExecutor`, `BaseConnection`, `Oid`) | yes |
| `org.postgresql.jdbc` | yes (`PgConnection`, `PgStatement`) | yes |
| `org.postgresql.util` | yes (`PSQLException`, `PGobject`) | yes |
| `org.postgresql.protocol` | no | no |

So `core` and `jdbc` -- the two names we would most want -- are unavailable.
This is not merely untidy:

- **JPMS makes it fatal.** Two resolved modules exporting the same package is a
  hard resolution error. `pg-java-core` exporting `org.postgresql.core` while
  `pg-java-pgjdbc-compat` exports the same package cannot even build in this
  reactor, let alone ship.
- **The classpath case is worse than an error.** Split packages across two jars
  silently shadow classes by jar order. ADR-0015 already documents that real
  pgjdbc is on most classpaths whether the application asked for it or not
  (Flyway, Liquibase, Testcontainers-JDBC, Debezium, Spring starters).
- **pgjdbc's JPMS module name is `org.postgresql.jdbc`** (`Automatic-Module-Name`
  in its manifest). No module of ours may take that name either.

**Constraint to preserve:** the driver modules (protocol, core, jdbc) must stay
package-disjoint from pgjdbc so that the driver and real pgjdbc can coexist.
That is true today by accident of `com.jackdb.*`; after the move it is true only
if we pick a second-level segment pgjdbc has not taken and will not later take
(section 3 makes the second half enforceable, not merely hopeful). The compat
module is the deliberate exception: it *replaces* pgjdbc and can never co-reside
with it.

## 3. Namespace: resolved

**Settled 2026-07-25: the project controls `org.postgresql`,** so both the
package root and the Maven `org.postgresql` groupId are available. There is no
legitimacy question and no need for a delegated sub-coordinate: publishing
`org.postgresql:postgresql-client` alongside pgjdbc's existing
`org.postgresql:postgresql` is the intended end state.

**What control does *not* change: everything in section 2.** That constraint is
technical, not political. Owning the namespace does not let us take
`org.postgresql.core`, `.jdbc`, or `.util`, because the obstacle is that *real
pgjdbc jars already in the wild* export those packages, and the JVM does not
care who is entitled to the name -- a split package is still a JPMS resolution
error and still silently shadows classes by jar order on the classpath. Section 4's
free second-level segment remains mandatory.

Two things follow *from* control and are worth acting on:

- **Reserve the segment on the pgjdbc side.** Since both projects now live under
  one namespace, `org.postgresql.client.*` should be recorded as taken so pgjdbc
  never grows into it, and pgjdbc's 33 packages recorded as off-limits to us.
  Cite that reservation in the ADR; it is what makes the choice permanent.
- **The compat module's mirroring is now legitimate.** `pg-java-pgjdbc-compat`
  shipping `org.postgresql.Driver` and friends was previously a shim occupying
  someone else's namespace. Under common ownership it is a sanctioned alternate
  implementation of those names -- worth stating plainly in the ADR, because it
  changes how the compat module should be described in the README and in
  ADR-0004's compatibility contract.

## 4. Naming options

Requirements: free in pgjdbc's namespace forever; legal Java; accurate in ten
years; reads well at four segments deep; no case-only distinction from an
existing type.

### Rejected

- **`org.postgresql.native.*` -- illegal.** `native` is a Java keyword and
  cannot be a package segment. This is the semantically obvious choice and it
  does not compile; recording it here so nobody re-derives it.
- **`org.postgresql.driver.*`** -- free and accurate, but differs from the
  existing `org.postgresql.Driver` class only by case. Both would ship from this
  same reactor. Legal, but a permanent readability and grep hazard in exactly
  the codebase that has to live with it.
- **`org.postgresql.modern.*`, `org.postgresql.v2.*`** -- both date themselves.
  "modern" is embarrassing in ten years; a version in a package name invites the
  question of what v3 does.
- **`org.postgresql.nio.*`, `org.postgresql.async.*`** -- actively wrong.
  ADR-0001 commits to blocking-style I/O on virtual threads, not an event loop.
- **`org.postgresql.pgx.*`** -- `pgx` is the dominant Go PostgreSQL driver.
  Permanent cross-ecosystem confusion.
- **`org.postgresql.pgjava.*`, `org.postgresql.jackdb.*`** -- "pg" and "java"
  both stutter inside `org.postgresql` in a Java package; a vendor name
  undercuts the point of leaving `com.jackdb`.

### Recommended: `org.postgresql.client`

`client` is the word PostgreSQL's own documentation uses for this thing (libpq
is "the C client library"; "client applications", "client authentication"). It
is free in pgjdbc's namespace, has no plausible future claim on it, carries no
date, no vendor, and no implementation detail, and reads correctly at depth:
`org.postgresql.client.protocol.message.DataRow`. It also correctly frames JDBC
as one facade over a client library rather than the whole product, which is the
project's actual thesis.

| module | JPMS module name | exported packages |
| --- | --- | --- |
| `pg-java-protocol` | `org.postgresql.client.protocol` | `org.postgresql.client.protocol`, `.buffer`, `.framing`, `.message` |
| `pg-java-core` | `org.postgresql.client.core` | `org.postgresql.client.core`, `.auth`, `.codec`, `.transport` |
| `pg-java-jdbc` | `org.postgresql.client.jdbc` | `org.postgresql.client.jdbc`, `.batch`, (`.sql` internal) |
| `pg-java-pgjdbc-compat` | `org.postgresql.client.compat` | unchanged `org.postgresql.*` mirror |

Every shipped module owns exactly one segment under the root; the root package
itself stays empty, as `com.jackdb.pgjava` is today. No module name collides
with pgjdbc's `org.postgresql.jdbc`.

### Why core sits under `.core` and not at the root

The alternative -- core exporting the root `org.postgresql.client`, so the
native API reads `org.postgresql.client.PgConnection` -- reads better at the
front door and would let "root package == stable tier" map onto ADR-0020's
stability tiers. It is rejected here for now, on two grounds:

- **It keeps the migration a pure prefix swap.** With core under `.core`, the
  entire rewrite is one substitution (`com.jackdb.pgjava` ->
  `org.postgresql.client`) with no class changing package. Promoting core to the
  root additionally flattens 108 files out of `.core`, turning the core commit
  into "move the namespace *and* reshape the public API" -- two logical changes
  in one diff, which is the same reason the `Pg` type prefix is out of scope.
- **Uniformity.** One segment per module is the shape the project already has
  and has proven; the migration should settle the namespace question and nothing
  else.

Note this is *not* a clash-avoidance argument, and should not be recorded as
one. JPMS package names are opaque strings with no nesting semantics, so core
owning the root would not constrain `.protocol` or `.jdbc`; and pgjdbc cannot
claim a package we invent. Root ownership would only have constrained a future
module of ours wanting root-level classes.

**Deferred, not lost: promote the public API to the root at N7.3.** It is free
before 1.0, and N7.3 already owns the adjacent questions (promote an interface
over `CoreConnection` or rename it, the `Pg` prefix, protocol types on the public
surface). Deciding the front-door shape there, as one deliberate API-shaping
pass, is better than smuggling it into a namespace move. The cost of waiting is
that `org.postgresql.client.core` sits one segment from pgjdbc's
`org.postgresql.core` while meaning the opposite thing -- theirs is internals
users are told to avoid, ours is the primary public API -- and that
`org.postgresql.client.core.CoreConnection` stutters.

**Honest cost of any `org.postgresql.*` placement:** our
`org.postgresql.client.jdbc.PgConnection` and pgjdbc's
`org.postgresql.jdbc.PgConnection` become same-simple-name types one segment
apart, so IDE auto-import gets ambiguous for precisely the users migrating from
pgjdbc. Unavoidable short of renaming our types; accepted.

**A free cleanup this enables.** The compat module carries
`org.postgresql.internal` (6 files), a package we invented inside pgjdbc's
namespace. Nothing outside the module references it, and -- contrary to an
earlier draft of this plan -- its `module-info` never exported it. Fold it to
`org.postgresql.client.compat.internal`.
The compat module's footprint in pgjdbc's namespace then matches pgjdbc's own
package set exactly, with nothing invented.

## 5. The other forever-names (decide alongside, do not discover later)

| thing | today | recommendation |
| --- | --- | --- |
| Maven groupId | `com.jackdb.pgjava` | **`org.postgresql`** (available per section 3), giving `org.postgresql:postgresql-client` beside pgjdbc's `org.postgresql:postgresql` |
| artifactIds | `pg-java-core`, ... | rename to `postgresql-client`, `postgresql-client-protocol`, `postgresql-client-jdbc`, `postgresql-client-pgjdbc-compat` |
| module directories | `pg-java-core/`, ... | rename to match artifactIds in the same wave; **but the checkout root stays `pg-java`** (decision 2) |
| system properties | `pgjava.claimPostgresqlScheme`, `pgjava.jdbc.autoRegister` (`PgDriver.java:63,110`) | `postgresql.client.claimPostgresqlScheme`, `postgresql.client.jdbc.autoRegister`; pre-1.0, so no deprecated alias |
| prepared-statement wire prefixes | `pgjava_s`, `pgjava_b` (`CoreConnection.java:600,1080`) | **unchanged in this migration** (decision 5); a later pass shortens them to single characters |
| JDBC URL scheme | `jdbc:pg:` | **no change.** Settled by ADR-0015 and independent of package naming |
| GraalVM metadata dirs | `META-INF/native-image/com.jackdb.pgjava/pg-java-jdbc/` | `META-INF/native-image/org.postgresql/postgresql-client-jdbc/`; the path is GraalVM's `<groupId>/<artifactId>` convention, so it must track both renames |

**Deliberately out of scope: the `Pg` type-name prefix.** Whether
`org.postgresql.client.PgConnection` should become `.Connection` is a separate
question from where the packages live. Bundling it would double the review
surface and the blast radius. Recommend package move only, type names byte-identical,
and revisit prefixes as its own decision before the N7.3 lockdown if at all.

## 6. Execution: commit sequence

A package move cannot be split per-module without a broken intermediate build --
moving protocol's packages breaks core, jdbc, and bench in the same instant. So
each commit is "move one module's packages **and** fix every consumer's imports",
bottom-up. Every commit compiles and passes `./mvnw verify` on its own, which
keeps bisect useful.

1. `docs(adr): ADR-0022 package root and coordinate naming` -- the decision,
   plus the index row. Lands first so subsequent commits can cite it.
2. `refactor(protocol)!: move to org.postgresql.client.protocol` -- protocol's
   own tree, its `module-info`, and the `import` lines in core/jdbc/bench/jmh.
3. `refactor(core)!: move to org.postgresql.client.core` -- core's tree and
   `module-info`; consumer imports in jdbc, compat, bench, jmh, native-smoke.
4. `refactor(jdbc)!: move to org.postgresql.client.jdbc` -- jdbc's tree,
   `module-info`, `META-INF/services/java.sql.Driver` content, GraalVM
   `reflect-config.json` (`typeReachable` and `name`), and
   `ModuleLayeringTest.BANNED_IMPORT_PREFIX` (`:29`).
5. `refactor(compat)!: rename the module and fold the internal package` --
   compat `module-info` module name plus `org.postgresql.internal` ->
   `org.postgresql.client.compat.internal`, unexported. Compat's mirrored
   `org.postgresql.*` classes do not move.
6. `refactor(bench)!: move the build-only modules` -- bench, bench-jmh,
   native-smoke.
7. `build!: rename Maven coordinates and module directories` -- groupId,
   artifactIds, `<module>` entries, dependency coords, GraalVM metadata
   directory paths, `git mv` of the module directories.
8. `ci: update workflow and script paths` -- `.github/workflows/ci.yml`,
   `scripts/*.sh`, `scripts/*.py`, `compat-suites/*/run*.sh`.
9. `docs: update the docs tree for the new package root` -- separate commit per
   the AGENTS.md rule that doc updates do not ride with code.
10. `test(compat): refresh baselines` -- only if section 7 shows movement, and
    only as its own commit.

`!` in the type marks the breaking change; there are no external consumers yet,
but the log should say so.

## 7. Mechanics

**Use `git mv` for directory trees** so rename detection survives and
`git log --follow` still works on 667 files.

Because core stays under `.core` (section 4), **no class changes package** --
the rewrite is a pure prefix swap, safe in one direction only:

- `com.jackdb.pgjava` -> `org.postgresql.client` (dotted: code, Javadoc
  `{@link}`, poms, service files, JSON, scripts)
- `com/jackdb/pgjava` -> `org/postgresql/client` (path form: scripts, CI,
  GraalVM metadata paths)
- bare `pgjava` -> case-by-case **only**; never blanket. It appears in system
  property names, wire statement prefixes, artifact/dir names, benchmark report
  filenames, and logger config, each with a different correct answer per
  section 5.

Only two pieces are not covered by the prefix swap, and both are deliberate:
the compat module's name (`com.jackdb.pgjava.pgjdbc` -> `org.postgresql.client.compat`,
preferring `compat` over a mechanical `pgjdbc`), and folding
`org.postgresql.internal` into `org.postgresql.client.compat.internal`.

The one-directional rewrite is what makes this safe: compat's own classes
declare `package org.postgresql...` and never contain `com.jackdb` except in
their imports, which *should* be rewritten. There is no regex that can
accidentally mangle the mirrored namespace.

Non-Java touchpoints checklist (each verified present in the tree today):

- `module-info.java` x4: module names, `exports`, `requires`, `provides ... with`
- `pom.xml` x9: groupId, artifactIds, `<module>`, dependency coords, jmh/shade/native config
- `META-INF/services/java.sql.Driver` (jdbc module's content; compat's stays `org.postgresql.Driver`)
- GraalVM: 5 JSON files plus their 2 `META-INF/native-image/<groupId>/<artifactId>/` directory paths
- `ModuleLayeringTest` banned-import constant; `AsciiSourcePolicyTest` path roots
- `simplelogger.properties` x4 (logger names are package-derived)
- `.github/workflows/ci.yml`; `scripts/` (4 sh, 2 py); `compat-suites/*/run*.sh` and `publish-shadow.py`

**Docs.** `docs/adr/README.md` says ADRs are append-only in spirit and superseded
rather than edited, which reads at first like "do not touch ADR bodies." The
rehearsal (section 11) shows that is the wrong reading for *identifiers*: three
ADRs carry fully-qualified names, and ADR-0020's is normative advice --
`exports com.jackdb.pgjava.core.internal.jdbc to com.jackdb.pgjava.jdbc;` --
which becomes unusable guidance once the names go stale. Append-only protects the
*decisions*, not the spelling of a class.

So: **rewrite identifiers in ADR bodies**, and have ADR-0022 record that
pre-migration ADRs had identifiers updated in place, so nobody reads their
present tense as a claim about history. Leave `docs/benchmarks/*`,
`docs/reviews/*`, and `docs/reviews/cleanup-001.md` alone -- they are dated measurements
and findings, where the old name is the correct name. Everything else under
`docs/`, plus `README.md` and `AGENTS.md` (whose "Packages: root is ..." line is
normative), gets the rewrite.

The docs blast radius is far smaller than the overall file count suggests: only
**8 files under `docs/` plus `AGENTS.md`** contain `com.jackdb` at all. Most docs
name the *project* ("pg-java"), not the package, so they move only if question 2
in section 10 renames the project.

## 8. Verification, and the two ways this fails silently

`./mvnw verify` catches the compile and gate surface, but the two real risks
both **pass green while being wrong**:

1. **The compat suites silently start testing real pgjdbc again.** This repo has
   already been burned by exactly this: the plan records that earlier
   "0 failures" numbers were vacuous because the test JVM was running real
   pgjdbc. The suites' run scripts reference our jar by coordinate and path, and
   step 7 changes both. The driver-identity guard must be confirmed to still
   fire after the rename -- not merely "the suite ran."
2. **The GraalVM gate stops applying.** Native-image metadata is discovered by
   `META-INF/native-image/<groupId>/<artifactId>/` convention. Get that path
   wrong and the metadata is simply not found: the smoke test may still pass for
   unrelated reasons while the gate has quietly stopped gating.

   **Partly guarded already** (found while rehearsing): a `NativeImageMetadataTest`
   exists in *both* `pg-java-jdbc` and `pg-java-pgjdbc-compat`, and each asserts
   the metadata resource is present at a hardcoded `BASE` path. Rename the
   directory without the constant (or vice versa) and it fails loudly, no GraalVM
   required. The residual gap is narrow but real: the constant is not checked
   against the module's actual Maven coordinates, so renaming *neither* still
   passes while the shipped path no longer matches the coordinates. Cheap fix
   worth folding into commit 7 -- derive the expected `BASE` from the groupId and
   artifactId instead of hardcoding it.

Required before declaring done:

- `./mvnw clean install` and `./mvnw verify` (Spotless, ASCII, layering, JaCoCo,
  enforcer). Run `./mvnw spotless:apply` first; import order shifts when the
  root package changes.
- `./mvnw verify -Pintegration-tests` -- the statement-name prefix change in
  section 5 is server-observable.
- The `native-smoke` profile, with the metadata directory paths eyeballed, not
  just the exit code.
- Both compat suites, with the identity guard's output read directly. Baselines
  should be byte-identical; any movement is a bug in the migration, not a
  baseline to refresh.
- A residue check: zero matches for `com\.jackdb` and `com/jackdb` outside the
  dated-docs exclusions.
- **Two mechanical checks the rehearsal proved necessary** (section 11); both
  catch damage that otherwise ships silently, so run them before every rename
  commit, not just at the end:
  - **Declared package matches directory** for every `.java` file. Catches a
    mis-nested tree move.
  - **No dotted package used where a path was meant** (`org\.postgresql\.client/`),
    allowlisting `META-INF/native-image/`, which legitimately uses the dotted
    groupId as a directory name.
- Test *counts*, not just exit status: unit and integration totals must match the
  pre-migration baseline exactly. A rename that silently stops collecting a test
  class still goes green.

## 9. Risk register

(The namespace-legitimacy risk in the first draft is closed by section 3.)

| risk | severity | mitigation |
| --- | --- | --- |
| Split package with pgjdbc or compat | build-breaking / silent shadowing | section 4's free second-level segment; a residue check that no driver module exports a pgjdbc package |
| pgjdbc later grows into `org.postgresql.client.*` | reintroduces the split package years later | record the segment reservation both ways in the ADR (section 3) |
| Compat suite silently tests pgjdbc | invalidates the parity numbers | read the identity guard output on every post-migration run |
| GraalVM metadata path drift | gate silently stops gating | verify the directory names track the new coordinates |
| Rename churn buries a real edit | review quality | one module per commit; `git mv` for trees; no behavior change in any rename commit |
| History becomes hard to follow | ongoing cost | `git mv` throughout; expect to pass `--follow` |

## 10. Decisions (settled 2026-07-25)

All six review questions are answered. Nothing below is open.

1. **Root segment: `org.postgresql.client`.** Accepted as proposed.
2. **The project is renamed too.** artifactIds become `postgresql-client`,
   `postgresql-client-protocol`, `postgresql-client-jdbc`,
   `postgresql-client-pgjdbc-compat`, and the module directories follow.
   **Exception: the checkout root stays `pg-java`** -- the local dev directory is
   deliberately untouched, so paths, IDE projects, and clones keep working. The
   reactor therefore has `pg-java/postgresql-client/`, which is intentional and
   should not be "fixed" later.
3. **Compat module name: `org.postgresql.client.compat`**, not the mechanical
   `.pgjdbc` the prefix swap would produce. One manual step in commit 5.
4. **System properties are renamed** to `postgresql.client.claimPostgresqlScheme`
   and `postgresql.client.jdbc.autoRegister`. Pre-1.0, so no deprecated aliases.
5. **Wire statement prefixes stay `pgjava_s` / `pgjava_b` for now.** Not part of
   this migration; a later pass shortens them to single characters for wire
   efficiency (pgjdbc uses `S_1`/`C_1`). Two consequences: bare `pgjava` remains
   in `CoreConnection.java` after the migration, so the residue check must target
   `com.jackdb` only and not bare `pgjava`; and the eventual change is
   server-observable, so it needs its own IT sweep. To be recorded in
   `docs/follow-up.md` when the migration lands.
6. **The `Pg` type-name prefix is intact.** No type renames in this migration.
   Promoting core's public API from `org.postgresql.client.core` to the root
   remains deferred to N7.3.

## 11. Rehearsal: the full migration was executed and tested in a throwaway clone

Done 2026-07-25 in a scratch clone, covering plan commits 2-7. The result is
**the plan's central claim holds** -- but only after seven scripting bugs, each
of which produced a wrong tree. Every one was caught by a check or a test, not
by reading the diff.

### Baseline, then result

| | unit tests | integration tests |
| --- | --: | --: |
| pre-migration baseline | 1192 (0 fail) | 652 in 113 classes (0 fail) |
| after the prefix swap | **1192 (0 fail)** | **652 in 113 classes (0 fail)** |

Per-module unit counts were identical too (protocol 240, core 494, jdbc 309,
compat 137, bench 12), so nothing was silently dropped from collection.
`./mvnw clean verify` and `./mvnw verify -Pintegration-tests` both green.
Scale: **11 package trees moved, 624 files rewritten**, and the residue check
left `com.jackdb` only in the three deliberately excluded dated docs.

### Spotless is mandatory, and it enlarges every rename commit

`com.jackdb.*` sorted *before* `java.*`; `org.postgresql.*` sorts *after* it.
So the swap alone fails `spotless:check` across the reactor, and
`spotless:apply` then rewrites **600 files (2273 insertions / 2272 deletions)**
of pure import reordering on top of the package change. Consequence for review:
the rename commits are not one-line-per-import diffs, and a reviewer should be
told the reordering is Spotless output, not hand-editing. Run
`spotless:apply` as part of each rename commit, not as a follow-up.

### Bugs the rehearsal caught in the package swap (commits 2-6)

1. **The tree move must strip the whole `com/jackdb/pgjava` suffix.** Deriving
   the source root with repeated `dirname` goes up one level too few and leaves a
   stray `com/`, nesting the moved tree one directory deep
   (`src/test/java/com/org/postgresql/client/...`). It hit all 11 trees at once.
2. **Escape the dots, and substitute the path form first.** An unescaped
   `com.jackdb.pgjava` is a regex whose dots also match `/`, so it rewrites the
   *path* form into the *dotted* replacement, yielding
   `org.postgresql.client/core/transport`. This broke `TransportBufferingTest`
   loudly (it builds a filesystem path from the package) and
   `pg-java-bench/pom.xml`'s five jacoco/shade `<exclude>` patterns **silently** --
   excludes that stop matching do not fail, they just quietly change what is
   measured. This is the pitfall most likely to survive into a real migration.
3. **`META-INF/native-image/<groupId>/` legitimately uses the dotted form,** so
   the check for bug 2 needs it allowlisted or it reports four false positives.
   (The check itself must escape its dots, for the same reason as bug 2.)

The rehearsal script lives in the session scratchpad rather than the repo; it is
a one-shot tool, and the durable output is the checklist above. Worth committing
under `scripts/` only if we want the migration reproducible after the fact.

### Commit 7 rehearsed too (coordinates and module directories)

Rehearsed separately on top of the swap, once decisions 2 and 3 were settled.
End state: groupId `org.postgresql`, the eight module directories renamed to
`postgresql-client*`, and **the checkout root left as `pg-java`** per decision 2,
so the reactor is `pg-java/postgresql-client/`. Full green again, with counts
still identical to baseline (1192 unit, 652 integration in 113 classes).

Four more pitfalls, all found by running it:

1. **Rename artifactIds longest-first.** A naive loop rewrites `pg-java-bench`
   inside `pg-java-bench-jmh`, and `pg-java-jdbc` inside `pg-java-pgjdbc-compat`,
   corrupting both. Sorting the rename map by descending key length fixes it.
2. **The GraalVM metadata path is two directory levels**, `<groupId>/<artifactId>/`,
   and both move. Renaming only the groupId level leaves a stale
   `org.postgresql/pg-java-jdbc/` that GraalVM silently will not find.
3. **The dotted groupId also lives inside metadata path *strings*** -- both
   `NativeImageMetadataTest` `BASE` constants and `docs/graalvm-native-image.md`.
   Those must become `org.postgresql` while the identically-spelled *package root*
   `org.postgresql.client` must not change. The only safe discriminator is the
   `META-INF/native-image/` prefix; a bare groupId substitution would rewrite the
   package root and destroy the migration. **The guard tests caught this loudly**,
   which is a live demonstration that section 8's mitigation actually works.
4. **`spotless:apply` must run again after the coordinate rename.** The longer
   artifactId pushes a path literal in `TransportBufferingTest` past the line
   limit. So Spotless runs twice: once after the package swap, once after commit 7.

A cross-check was added that validates each shipped metadata directory against
its module's own artifactId (parsed from outside the `<parent>` block -- the first
`<artifactId>` in a child pom is the parent's, which produced a false failure).

### Not covered

- **The compat suites.** Expensive, and they are the post-migration check per
  section 8; committed baselines are unaffected by a rehearsal in a clone.
- **The GraalVM native-image gate.** No GraalVM on this host, so the
  `native-smoke` profile did not activate; CI covers it. The two
  `NativeImageMetadataTest` classes did run, and did their job.
- **The repo name on the hosting side**, which decision 2's project rename
  implies but no file in the tree controls.

## 12. What the real run surfaced beyond the rehearsal

The rehearsal moved every segment in one pass. The real migration moved them one
per commit, which exposed three things the single-pass rehearsal could not.

- **References to the package root with no segment after it.** The three test
  `simplelogger.properties` files configure
  `org.slf4j.simpleLogger.log.com.jackdb.pgjava`, which no per-segment rewrite
  matches. Nothing fails when a logger name goes stale -- it simply stops
  applying -- so this is the quietest breakage in the whole migration. Any
  segment-at-a-time migration needs a final sweep for the bare root.
- **The compat suite's identity guard changed character.** It proves the suite is
  running our driver by loading `CoreConnection`, and that class moved from
  `com.jackdb.pgjava.core` to `org.postgresql.client.core`. The discriminator
  used to be an entirely separate package root; it is now one segment inside
  `org.postgresql`. It remains sound because pgjdbc has no `org.postgresql.client`
  -- which makes ADR-0022's reservation of that segment load-bearing for the
  compat suite, not merely tidy.
- **A correction to this plan.** Section 4 claimed the compat module exported
  `org.postgresql.internal` and that the export was therefore removable. It never
  exported it. The fold is still worth doing, for the footprint reason, but the
  export rationale was wrong.
