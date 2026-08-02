# Static analysis: what to add, what to skip

Status: **N1.9 is closed; kept as the decision record, not a live tracker.** In the build
today: `-Xlint:all,-this-escape` under `-Werror`, and NullAway at ERROR over the protocol
and core packages (Error Prone is present only as NullAway's carrier, under
`-XepDisableAllChecks`). Not adopted: forbidden-apis, SpotBugs/FindSecBugs, revapi.
Extending NullAway to the jdbc and compat modules is tracked in `docs/follow-up.md`
(N1.9). Below is the case for and against each.

The constraint stated up front, because it decides most of these: **the build must
stay fast and must not become a place where correct code has to argue with a tool.**
Timings as measured on the dev box when the decision was taken, `-T 1`, warm local repo:

| build | wall clock |
| --- | --: |
| `clean compile` | 23 s |
| `clean verify` (unit tests + all gates) | 64 s before, 49 s after adding Error Prone/NullAway (within run-to-run noise) |

A tool that adds a few seconds is free. One that adds a minute to every `verify` will
get skipped with `-D...skip=true` within a week, which is worse than not having it.

## Where we already are

Five gates exist and none of them is a general-purpose analyser:

| gate | catches | cost |
| --- | --- | --- |
| Spotless (palantir-java-format) | formatting | ~2 s |
| `AsciiSourcePolicyTest` | non-ASCII in source and docs | ~2 s |
| `ModuleLayeringTest` | jdbc/compat importing protocol directly | negligible |
| `NoSynchronizedSourcePolicyTest` | `synchronized` anywhere in shipped code (ADR-0001) | negligible |
| `ApiSurfaceManifestTest` | undeclared public types on the exported surface (ADR-0020) | negligible |
| JaCoCo | 20% line/branch floor | included above |

They are narrow by design: each encodes one project-specific invariant that no
off-the-shelf tool knows about. What is missing is the generic stuff -- null
handling, resource leaks, API misuse -- which is what the tools below are for.

## `-Xlint:all` -- **adopted and gated**

Free (it is javac), zero build-time cost, no dependency. Now `-Werror` with
`-Xlint:all,-this-escape`; the backlog below is cleared.

It paid for itself on the first clean build by finding a real API leak:
`HostAndPort` had been moved to a non-exported package while still appearing in
`PgConnectionConfig`'s and `SocketTransport`'s public signatures, so callers could
invoke those methods but not name the type. `ApiSurfaceManifestTest` could not see
that -- it checks which *types* are exported, not whether exported *signatures* are
reachable. Complementary gates, both worth having.

### The remaining 59 warnings, triaged

| category | count | verdict |
| --- | --: | --- |
| exported class exposes an implicit public constructor | 18 | **Fix.** A default constructor on a utility class is unintended public API. One `private X() {}` each. |
| missing `serialVersionUID` | 15 | **Fix.** These are the exception tree. Driver exceptions cross process boundaries (app servers, remoting); without an explicit ID, deserialization breaks on any recompile. |
| `this-escape` | 10 | **Suppress the category.** Java 21's noisiest lint. Ours are constructors calling overridable methods on `final` classes, which cannot actually be subclassed. Real-bug rate here is zero and the fixes would be contortions. |
| raw types | 5 | **Fix.** `Codec`, `PgRange`, `PgMultirange` used raw in the encoder and range codecs; genuine generics sloppiness in code that does unchecked casts anyway. |
| compat signature leaks (`requires transitive`) | 5 | **Fix by declaring intent.** `PSQLException` exposes `PgException`, `PGInterval` exposes `PgInterval`. Either mark the compat module's dependency transitive or stop exposing those types. |
| `auto-closeable resource ignored` | 2 | **Suppress locally.** The `try (X ignored = ...)` idiom is deliberate -- the resource is being closed, not used. |
| deprecation | 2 | **Keep.** One is `Thread.getId()` in the bench; one is `setUnicodeStream`, a deprecated `java.sql` method we are *required* to implement. |
| `module not found: org.postgresql.client.jdbc` | 1 | **Keep.** Core's qualified export names a module compiled later in the reactor. Benign and unavoidable. |
| redundant cast | 1 | **Fix.** Trivial. |

**Done (2026-07-26).** All of the above are fixed and `-Werror` is on, so the backlog
cannot silently regrow. Two turned out to be judgement calls I got wrong on the first
pass and corrected: `ProtocolEncoder` and `CodecRegistry` looked like stateless helpers
but are constructed by callers, so they keep public constructors.

## Candidates, ranked by value per unit of friction

### 1. NullAway -- **adopted; core and protocol are clean**

Error Prone plugin; needs Error Prone as the carrier. Landed 2026-07-26.

**Where it stands.** ERROR severity over `org.postgresql.client.protocol` and all of
`org.postgresql.client.core` (the package prefix covers `codec`, `auth`, `transport` and
`internal`). `postgresql-client-jdbc` and the compat layer are not yet annotated and are
unmeasured; `docs/follow-up.md` carries that item, including why the next pass should not
be scripted.

The core package started at 146 findings, measured with `-Xmaxwarns` raised (javac caps at
100 by default, which is what made earlier surveys read as exactly "100"). A scripted
attempt was backed out: deriving fixes from the messages cascades outward faster than it
closes (the dominant category grew from 34 to 78 across four rounds), and it produces
annotations that are simply wrong -- `codecContext()` was marked `@Nullable` when it can
never return null. On a Stable type that is a published contract that is false.

Reading one file (or one closely-related group) per commit converged instead, 146 to 0
across eight commits, with the count never rebounding after a commit landed.

**What the passes actually found.** Overwhelmingly, nullability the code already depended
on and only a comment recorded -- `CodecRegistry`'s lookups, `AuthExchange.host()` being
absent on a Unix socket, `StartupResult.backendKeyData` being null when the server sends
none (which is precisely why `backendProcessId()` can return 0), every optional TLS setting
on `SslConfig`, and both bounds of an unbounded `PgRange`. Turning those into declarations
is the value: they were invariants a reader had to take on trust. A second, smaller group
were invariants that wanted an explicit assertion rather than an annotation -- the
prepared-statement cache when caching is disabled, the transient row on a result that
cannot yield one, `sessionState` before the handshake resolves it.

It also found four things worth fixing rather than annotating. `ArrayCodecs.register` and
`RangeCodecs.registerRange` passed a possibly-null lookup straight into a codec
constructor, correct only because of registration order in `Codecs.defaultRegistry()` --
now an explicit `requireNonNull` that names the OID. `PgServiceFile` would have thrown an
NPE on a `pg_service.conf` whose first non-comment line was a bare key before any
`[section]` header. `TypeCache` registered a domain codec over a possibly-null base type.
And the `lo_*` fastpath decoders folded an absent result into a length-check message that
named the wrong problem.

**Cost.** Negligible: `clean verify` measured 64 s before Error Prone/NullAway and 49 s
after, i.e. within run-to-run noise. No separate build phase.

### 2. Error Prone -- **adopt, as NullAway's carrier and on its own merits**

**Pro.** Runs inside javac, so no separate phase -- the cheapest way to get real
analysis. Its default ERROR checks are near-zero false positive by policy
(`ReferenceEquality`, `MissingOverride`, `EqualsHashCode`, format-string checks).
Notably relevant here: it catches `==` on boxed types and mistaken `equals` across
types, both easy to hit in codec and metadata code.

**Con.** Historically painful on new JDKs -- it needs `--add-exports` javac flags
and lags major JDK releases, which matters because we now build on 21 *and* 25. That
is the real cost, not the analysis. Budget for it breaking on a JDK bump.

**Verdict: adopt at ERROR severity only.** Do not enable the WARNING tier; that is
where the opinionated checks live and where arguments with the tool start.

### 3. SpotBugs (+ FindSecBugs) -- **adopt for the protocol and codec modules only**

**Pro.** Bytecode analysis, so it sees things source-level tools miss: unclosed
streams on exception paths, ignored return values, integer overflow in size
arithmetic. That last one is directly on point -- `FrameReader` and `PgReadBuffer`
do bounds arithmetic on attacker-controlled lengths, and we have already had one
overflow bug there (`analysis-013 F14`). FindSecBugs adds crypto/TLS checks relevant
to the SCRAM and TLS code.

**Con.** The slowest option: a separate `verify`-phase pass over all bytecode,
plausibly +20-40 s on this tree, which is a ~50% increase on `clean verify`. Also
the noisiest -- `EI_EXPOSE_REP` (returning a mutable array) will fire constantly on
code that returns `byte[]` deliberately for performance, and suppressing that class
of finding is most of the setup work.

**Verdict: adopt narrowly.** Scope it to `postgresql-client-protocol` and the codec
packages, where the value is concentrated and the module is small, and exclude
`EI_EXPOSE_REP*` wholesale. Run it in CI only, not in the local default build.

### 4. forbidden-apis -- **adopt, cheap and well-targeted**

**Pro.** Nearly free (a bytecode scan, ~2 s) and enforces things this project
already cares about by convention: default-locale/charset methods (`String.format`
without a `Locale`, `new String(byte[])` without a charset) are exactly the bugs a
driver hits when a user's locale is Turkish. `ReporterLocaleTest` exists because of
this class of bug. It can also ban `System.out`, and JDK-version-inappropriate APIs.

**Con.** Signature-list maintenance; occasional legitimate use needs a suppression.

**Verdict: adopt.** Best value-to-cost ratio after `-Xlint`.

### 5. Checkstyle -- **skip**

**Pro.** Ubiquitous, configurable.

**Con.** It overwhelmingly checks style, and Spotless with palantir-java-format
already decides style mechanically and unarguably. Adding Checkstyle means
maintaining a second opinion about formatting that can disagree with the first. Its
non-style checks are a weak subset of Error Prone's.

**Verdict: skip.** Pure friction here.

### 6. PMD -- **skip**

**Pro.** Broad rule set; the CPD copy-paste detector is genuinely useful.

**Con.** High false-positive rate, rule sets need heavy curation, and it overlaps
Error Prone and SpotBugs without beating either. The main unique value (CPD) does
not justify the ruleset maintenance.

**Verdict: skip.** Reconsider CPD alone if duplication becomes a concern.

### 7. revapi / japicmp -- **defer to first release, then mandatory**

**Pro.** ADR-0020 section 4 asks for exactly this: fail the build on an unapproved
breaking change to the Stable surface.

**Con.** Diffs against the last *released* artifact, and nothing is published, so it
currently has nothing to compare. `ApiSurfaceManifestTest` is the pre-1.0 stand-in
and covers type membership, though not member-level compatibility.

**Verdict: defer, but wire it the moment N7.1 publishes a first artifact.** This is
the gate that makes the Stable tier mean anything across versions.

## Recommended sequence

1. DONE. Clean the ~40 real `-Xlint` warnings, then `-Werror` with `-this-escape`. *No new
   dependencies, no build-time cost.*
2. **forbidden-apis.** Cheap, catches a bug class this project has already been bitten
   by. Still open.
3. DONE, partly. **NullAway** at ERROR once `@NullMarked` is applied, carried by Error
   Prone. Error Prone's own checks were left off (`-XepDisableAllChecks`), so the "on its
   own merits" half of the case above is still unspent.
4. **SpotBugs + FindSecBugs, scoped to protocol/codec, CI-only.** Still open.
5. **revapi** at first release. Still open.

Steps 1-2 should leave `clean verify` under ~70 s. Step 3 adds compile overhead but
no new phase. Step 4 is the only one that meaningfully slows the build, which is why
it is scoped and CI-only.

## What to keep resisting

Anything that produces a "score", anything requiring a server (SonarQube), and any
tool whose default configuration must be argued down before the build is green. The
existing gates work because each one encodes a decision this project actually made.
A tool that imports someone else's decisions wholesale will be disabled the first
time it blocks a correct change, and a disabled gate is worse than none -- it looks
like coverage that is not there.
