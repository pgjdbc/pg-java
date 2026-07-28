# ADR-0020: Core public API surface and stability tiers

Status: Accepted (2026-07-25; implemented 2026-07-27, see Implementation status)

## Context

`postgresql-client` exports four packages (`core`, `core.auth`, `core.codec`,
`core.transport`) and, through them, roughly sixty `public` types. That set grew
organically as the executor was built, and "reachable from another module" became
the de facto definition of "public API". It is not a deliberate contract.

The consequences are already visible:

- Pure internals are `public` only because something else in the module needed
  them: `CoreConnection`, `WireChannel`, `StartupOrchestrator`, `StartupResult`,
  `ResultFormatPolicy`, `ParameterTyping`. Nothing marks them as off-limits.
- The in-repo JDBC layer reaches straight into concrete internals
  (`CoreConnection`, `BufferedResultStream`, `CorePreparedStatement`) instead of
  interfaces, so those classes cannot change shape without breaking the adapter.
- `core.codec` and `core.transport` are exported to every consumer yet imported
  by nothing in this repository. They are unbounded SPI surface that no one has
  agreed to keep stable.

Without an explicit, minimal, enforced public surface we cannot evolve internals
across versions without risking downstream breakage, and we cannot tell a user
which types they may depend on. ADR-0006 committed to an interface-first native
API; this ADR draws the line around what that API actually is and how it is kept
minimal. It refines ADR-0002 (module boundaries) at the type level.

## Decision

Treat "exported" and "supported" as different things. The supported surface is an
explicit allowlist, kept minimal, tiered by stability, and enforced by the module
system and CI, not by convention.

### 1. Stability tiers

Every `public` type in an exported core package is exactly one of:

- **Stable**: covered by the compatibility contract. Backward compatible within a
  major version. Breaking it requires a major-version bump and a superseding
  entry in the surface manifest.
- **Experimental**: exported for early use and feedback. May change or be removed
  in any release. Carries `@Experimental` and a javadoc note. No guarantee.
- **Internal**: not part of the surface. Must not be referenced outside the core
  module except by explicitly named friend modules. May change at any time.

Tier is a deliberate choice recorded in the manifest, never inferred from
visibility.

### 2. Enforcement by the module system, not documentation

- Internal types move into non-exported `org.postgresql.client.core.internal` (and
  sub-packages). JPMS then makes them unreachable to other modules. This covers
  `CoreConnection`, `WireChannel`, `StartupOrchestrator`, `StartupResult`,
  `ResultFormatPolicy`, `ParameterTyping`, and peers.
- Internals that only the in-repo adapters legitimately need use **qualified
  exports**, not public export:
  `exports org.postgresql.client.core.internal.jdbc to org.postgresql.client.jdbc;`.
  `BufferedResultStream` and `CorePreparedStatement` move here so JDBC keeps
  working while third parties cannot bind to them.
- Only Stable and Experimental types live in unqualified `exports` packages.
- `core.codec`, `core.transport`, and the SPI portion of `core.auth` are
  classified Experimental until we deliberately commit them; they are not Stable
  by default just because they are exported today.

### 3. The surface manifest is the canonical list, not this ADR

The enumerated allowlist lives in `docs/api-surface.md`, a living document: one
row per Stable and Experimental type, its tier, and the feature it supports.
ADRs are append-only and must not carry a list that churns every release. This
ADR sets the policy; the manifest holds the membership. A type is Stable only if
it appears in the manifest as Stable; absence means Internal.

### 4. CI gate

A binary-compatibility check (revapi or japicmp) diffs the Stable surface against
the last released artifact and fails the build on an unapproved breaking change.
Experimental and Internal types are exempt. Adding to the manifest is a reviewed
change; removing or breaking a Stable entry requires a major bump.

### 5. Minimality principle

A type earns a place on the surface only when a supported feature requires a
consumer to name it. Prefer exposing interfaces and value types; keep concrete
orchestration classes Internal. When in doubt, ship Internal or Experimental; it
is cheap to promote and expensive to demote.

### 6. Behavioral surface is interface-backed

A consumer must never hold a concrete core class for anything it calls behavior
on. If a type exposes behavior a caller invokes (a connection, statement, result
stream, pipeline, large object, COPY stream), the Stable/Experimental surface is
an **interface**, and the implementation is an Internal `Core*`/`Simple*` class.
This is the only way to stop callers binding to implementation methods we never
intended to support: a concrete class leaks every `public` member and every
future one, an interface exposes exactly the contract.

The split:

- **Behavioral service types -> interface, impl Internal.** Follows the existing
  `PgConnection`/`CoreConnection`, `Row`/`SimpleRow`, `RowMetadata`/
  `SimpleRowMetadata` pattern. The `Pg`-prefixed (or unprefixed) name is the
  interface; the implementation carries a `Core`/`Simple` name and is not
  exported. Every non-interface method on an impl is invisible to consumers by
  construction.
- **Value, data, and config types -> concrete allowed.** Records, enums, the
  exception tree, and builders/factories (`PgInterval`, `ServerVersion`,
  `SizeLimits`, `IsolationLevel`, `PgException`, `PgConnectionConfig`,
  `PgConnections`) stay concrete. They carry no swappable implementation to hide,
  and forcing interfaces on them is pure ceremony. Their public members are the
  surface and are reviewed as such.

Types that violate this today and must have interfaces extracted (impl moved
Internal): `PgPipeline`, `PgPipelineBatch`, `PgPipelineStatement`,
`PgCopyInStream`, `PgCopyOutStream`, `PgLargeObject`, and `CorePreparedStatement`
(becomes a `PgPreparedStatement` interface). `BufferedResultStream` is already
covered by the `ScrollableResultStream` interface; consumers bind to that and the
class goes Internal.

### Initial classification (seed for the manifest)

Grounded in the current inventory and actual downstream usage. To be finalized in
`docs/api-surface.md`.

- **Stable**: `PgConnection`, `PgConnections`, `PgConnectionConfig`,
  `PgConnectionListener`; the result model (`PgResultStream`,
  `ScrollableResultStream`, `Row`, `RowMetadata`, `ColumnMetadata`,
  `ResultSummary`, `RowConsumer`, `RowMapper`); value types (`PgComposite`,
  `PgInterval`, `PgRange`, `PgMultirange`, `PgNotification`, `PgNotice`,
  `PgServerMessage`, `TypedNull`, `ServerVersion`, `Capabilities`,
  `SessionState`, `SizeLimits`); the config enums (`AuthMethod`, `Autosave`,
  `ChannelBindingMode`, `IsolationLevel`, `ProtocolVersionPolicy`, `QueryMode`,
  `SslMode`, `SslNegotiation`, `StringType`, `TargetServerType`); the exception
  tree (`PgException` and subclasses, `PgExceptions`); the pipeline and
  large-object/COPY API, as interfaces per #6 (`PgPipeline`, `PgPipelineBatch`,
  `PgPipelineStatement`, `PgCopyInStream`, `PgCopyOutStream`, `PgLargeObject`);
  `Oids`, `Secret`,
  `SslConfig`, `RequireAuth`.
- **Experimental**: `core.codec.*` (the `Codec` SPI, `CodecRegistry`, `Codecs`,
  `CodecContext`, `AbstractCodec`, `UserTypeCodecs`, `CompositeText`);
  `core.transport.*` (`Transport` and impls); the `core.auth` SPI
  (`AuthenticationProvider`, `Authenticator`, `AuthExchange`,
  `AuthenticationContext`, `StandardAuthenticator`, `TrustAuthenticator`);
  `CorePreparedStatement` and any describe-only metadata entry point.
- **Internal** (move out of exported packages or qualify to `org.postgresql.client.jdbc`):
  `CoreConnection`, `WireChannel`, `StartupOrchestrator`, `StartupResult`,
  `BufferedResultStream`, `ResultFormatPolicy`, `ParameterTyping`,
  `ConnectionStringParser`, `Redaction`, `ServerErrors`.

## Consequences

- Internals can change freely: the type system, executor, orchestration, and
  transport can be reworked without touching a committed contract, which was the
  whole reason for this ADR.
- The JDBC layer stops depending on concrete core classes and either uses
  interfaces or a qualified-export friend package; that refactor is the main
  up-front cost.
- Interfaces must be extracted for the behavioral types that ship concrete today
  (#6): `PgPipeline`, the pipeline handles, the COPY streams, `PgLargeObject`,
  and `CorePreparedStatement` -> `PgPreparedStatement`. Mechanical but non-trivial
  churn, and the point at which consumers stop being able to bind to methods we
  never meant to support.
- Users get an unambiguous answer to "what may I depend on": the manifest.
  Experimental is an honest signal, not a trap.
- The CI gate makes an accidental breaking change fail the build instead of
  shipping. New surface is a deliberate, reviewed addition.
- Some currently-exported packages (`codec`, `transport`) are demoted from
  implicit-stable to Experimental. If external users already depend on them, the
  demotion is a documentation change, not a code break, and can be reconsidered
  per package.

## Alternatives considered

- **Annotations only** (`@Internal` javadoc tags, no package moves): documents
  intent but enforces nothing; the current problem is precisely that visibility
  and intent diverged. Rejected as the primary mechanism, kept as the marker for
  Experimental.
- **A single `internal` marker package without qualified exports**: hides
  internals from third parties but also from the in-repo JDBC layer, which
  genuinely needs a few of them. Qualified exports express "friend, not public"
  exactly.
- **Do nothing / freeze the current surface as-is**: locks in ~60 types,
  including pure orchestration classes, as permanent contract. Directly defeats
  the goal of being able to change internals.

## Implementation status (2026-07-26; section 6 completed 2026-07-27)

Accepted and implemented. No type this ADR classifies Internal is reachable from
outside the module.

**Done**

- Tiers and manifest (sections 1 and 3): `docs/api-surface.md` enumerates every
  Stable and Experimental type, and `@Experimental` marks the tier in javadoc.
- Enforcement (section 4), adapted. The revapi/japicmp gate this ADR asks for
  diffs against the last released artifact, and nothing is published, so it has
  nothing to diff. `ApiSurfaceManifestTest` is the pre-1.0 mechanism: it reflects
  over the exported packages and fails when a public type has no tier, when the
  manifest names a type that is gone, or when the annotation and the manifest
  disagree. It caught every surface change made while implementing this ADR,
  including the last three leaving. The binary-compatibility gate is still wanted
  at the first release (N7.1/N7.3).
- Interface extraction (section 6) for the connection and statement:
  `PgConnection` grew from a 10-method skeleton into the native API, and
  `PgPreparedStatement` splits `CorePreparedStatement` the same way.
- Internals unreachable (section 2), by two mechanisms.

**Two corrections to this ADR, found by building it**

- Section 2 assumed `CoreConnection` would need a qualified export to the
  adapter modules. Once `PgConnection` carried the native API, neither module
  had a reason to name the class, so no export was needed. (The premise also
  named only `org.postgresql.client.jdbc` as a friend; the compat module
  postdates this ADR and would have needed naming too.)
- Section 2's remedy -- "internal types move into non-exported
  `org.postgresql.client.core.internal`" -- is not the only one, and was the
  expensive one for the last three types. `CoreConnection`,
  `CorePreparedStatement` and `BufferedResultStream` collaborate with about
  thirty package-private classes in `core`. Those collaborators are *already*
  unreachable outside the module: package-private and non-exported are the same
  guarantee. Relocating would have meant inflating all of their members to
  `public` to survive the package split -- buying nothing that dropping three
  `public` modifiers already provided. Relocation is right when a type must be
  reachable from elsewhere *inside* the module (which is why the qualified-export
  package exists); visibility reduction is right when it need not be.

  Relocating the engine remains available as organisational tidying. It is no
  longer a compatibility question.

- The rest of section 6, completed 2026-07-27. `PgPipeline`, `PgPipelineBatch`,
  `PgPipelineStatement`, `PgCopyInStream`, `PgCopyOutStream` and `PgLargeObject`
  are interfaces; `CorePipeline`, `CorePipelineStatement`, `CorePipelineBatch`,
  `CoreCopyInStream`, `CoreCopyOutStream` and `CoreLargeObject` implement them and
  are package-private. Unlike the relocation this one could not be solved with a
  modifier -- callers must name these types -- so each got the treatment
  `PgConnection` and `PgPreparedStatement` had.

  Nothing outside core changed: callers named these types only for locals, fields
  and one array. Writing the contracts down settled two things that had only been
  behavior: neither COPY stream's `close()` throws, and a `PgLargeObject` handle is
  valid only inside the transaction that opened it.

**Protocol types on the public surface, settled 2026-07-28 (N7.3)**

Core declares `requires transitive org.postgresql.client.protocol`, so any
protocol type in an exported signature is one every consumer must be able to
name: the module layering becomes part of the published contract. That is a
seam, and the question left open was whether to close it before 1.0.

**Keep it, deliberately and narrowly.** Five protocol types reach the public
surface, in three groups:

| type | seam |
| --- | --- |
| `buffer.ByteSlice`, `buffer.PgWriteBuffer` | the codec SPI |
| `message.AuthenticationRequest`, `message.FrontendMessage` | the authenticator SPI |
| `ProtocolDecoder` | `SizeLimits` builds the decoder that enforces them |

Both SPIs exist precisely so a caller can read and write wire bytes. Wrapping
the buffer types in core-owned equivalents would put an indirection on the
driver's hottest write path to buy a layering the SPI's own purpose contradicts,
and wrapping the auth messages would mean re-declaring the protocol's own
vocabulary. The seam is honest: both SPIs are Experimental, which is exactly the
signal for "this may move".

What was missing was not a decision but a bound. `ProtocolTypeExposureTest`
reflects over the exported packages and fails when a protocol type reaches a
public or protected member without being listed, naming the member. Widening
this seam by accident -- a codec helper here, a convenience factory there -- is
easy, and narrowing it after 1.0 is not possible at all; now it takes an
explicit edit. A listed type that stops appearing also fails, so the list cannot
rot into a blanket permission.

**Still open**

- Nothing in this ADR. The binary-compatibility gate of section 4 waits on a first
  published artifact (N7.1/N7.3), which is the one piece no pre-1.0 mechanism can
  stand in for.
