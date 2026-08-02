# Static analysis: which tools we run, and why not the others

The decision record for the driver's static-analysis tooling. It says what is in the
build, what was considered and rejected, and what is scoped but not yet adopted. It is
not a tracker: open work lives in `docs/plans/overall.md` and `docs/follow-up.md`.

The constraint that decides most of these, stated up front: **the build must stay fast
and must not become a place where correct code has to argue with a tool.** A tool that
adds a few seconds is free. One that adds a minute to every `verify` will get skipped
with `-D...skip=true` within a week, which is worse than not having it. Error Prone and
NullAway were measured against that bar when they landed and came in within run-to-run
noise on `clean verify`.

## In the build today

Six gates encode project-specific invariants that no off-the-shelf tool knows about:

| gate | catches |
| --- | --- |
| Spotless (palantir-java-format) | formatting |
| `AsciiSourcePolicyTest` | non-ASCII in source and docs |
| `ModuleLayeringTest` | jdbc/compat importing protocol directly |
| `NoSynchronizedSourcePolicyTest` | `synchronized` anywhere in shipped code (ADR-0001) |
| `ApiSurfaceManifestTest` | undeclared public types on the exported surface (ADR-0020) |
| JaCoCo | 20% line/branch floor, a regression tripwire rather than an assurance gate |

Two general-purpose analysers run alongside them, both inside javac (no separate build
phase), configured in the root `pom.xml`:

- **`-Xlint:all,-this-escape` under `-Werror`.** Free, since it is javac. `this-escape`
  is the one exclusion: Java 21's noisiest lint, and ours are constructors of `final`
  classes calling overridable methods, where the hazard it warns about cannot occur.
  `-Werror` keeps the rest at zero rather than letting a backlog regrow. It paid for
  itself on the first clean build by catching an API leak `ApiSurfaceManifestTest`
  structurally cannot see: `HostAndPort` had moved to a non-exported package while still
  appearing in public signatures, so callers could invoke those methods but not name the
  type. The manifest test checks which *types* are exported, not whether exported
  *signatures* are reachable. Complementary gates, both worth having.
- **NullAway at ERROR** over `org.postgresql.client.protocol` and all of
  `org.postgresql.client.core` (the prefix covers `codec`, `auth`, `transport`,
  `internal`). Error Prone is present only as NullAway's carrier, with every one of its
  own checks off via `-XepDisableAllChecks`.

## Rejected

- **Checkstyle.** It overwhelmingly checks style, and Spotless with palantir-java-format
  already decides style mechanically and unarguably. Adding Checkstyle means maintaining
  a second opinion about formatting that can disagree with the first. Its non-style
  checks are a weak subset of Error Prone's. Pure friction here.
- **PMD.** High false-positive rate, rule sets need heavy curation, and it overlaps Error
  Prone and SpotBugs without beating either. Its one genuinely unique feature is the CPD
  copy-paste detector, which does not justify the ruleset maintenance. Reconsider CPD
  alone if duplication becomes a concern.

Also worth continuing to resist, as a class: anything that produces a "score", anything
requiring a server (SonarQube), and any tool whose default configuration must be argued
down before the build is green. The existing gates work because each one encodes a
decision this project actually made. A tool that imports someone else's decisions
wholesale will be disabled the first time it blocks a correct change, and a disabled gate
is worse than none -- it looks like coverage that is not there.

## Accepted but not yet adopted

These are decided in principle, including their scope. The scope is the point: adopting
any of them unscoped would trip the constraint above. The first three are plan items
N1.23, N1.24, and N1.25 respectively.

- **forbidden-apis.** Nearly free (a bytecode scan) and enforces what this project
  already cares about by convention: default-locale and default-charset methods
  (`String.format` without a `Locale`, `new String(byte[])` without a charset) are
  exactly the bugs a driver hits when a user's locale is Turkish, which is why
  `ReporterLocaleTest` exists. It can also ban `System.out` and JDK-version-inappropriate
  APIs. Cost is signature-list maintenance plus the occasional suppression. Best
  value-to-cost ratio of what is left.
- **Error Prone's own checks, at ERROR severity only.** Its default ERROR tier is
  near-zero false positive by policy (`ReferenceEquality`, `MissingOverride`,
  `EqualsHashCode`, format-string checks); relevant here because `==` on boxed types and
  mistaken `equals` across types are both easy to hit in codec and metadata code. Do not
  enable the WARNING tier, which is where the opinionated checks live and where arguments
  with the tool start. The real cost is not the analysis: Error Prone historically needs
  `--add-exports` javac flags and lags major JDK releases, which matters because we build
  on 21 *and* 25. Budget for it breaking on a JDK bump.
- **SpotBugs + FindSecBugs, scoped to `postgresql-client-protocol` and the codec
  packages, CI-only, excluding `EI_EXPOSE_REP*` wholesale.** Bytecode analysis sees what
  source-level tools miss: unclosed streams on exception paths, ignored return values,
  integer overflow in size arithmetic. That last one is directly on point, since
  `FrameReader` and `PgReadBuffer` do bounds arithmetic on attacker-controlled lengths
  and have already had one overflow bug there; FindSecBugs adds crypto/TLS checks
  relevant to the SCRAM and TLS code. It is also the slowest option (a separate
  `verify`-phase pass over all bytecode) and the noisiest: `EI_EXPOSE_REP` fires
  constantly on code that returns `byte[]` deliberately for performance, and suppressing
  that class of finding is most of the setup work. Hence narrow, and out of the local
  default build.
- **revapi (or japicmp), at first release.** ADR-0020 section 4 asks for exactly this:
  fail the build on an unapproved breaking change to the Stable surface. It diffs against
  the last *released* artifact, and nothing is published yet, so it currently has nothing
  to compare; `ApiSurfaceManifestTest` is the pre-1.0 stand-in and covers type membership
  but not member-level compatibility. This is the gate that makes the Stable tier mean
  anything across versions, so it wants wiring the moment a first artifact exists.

Extending NullAway to `postgresql-client-jdbc` and the compat layer is also still open,
and carries a specific warning about how not to do it: see `docs/follow-up.md`, N1.9.
