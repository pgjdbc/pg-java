# ADR-0022: Package root, module names, and Maven coordinates

Status: Accepted

## Context

The driver shipped under the package root `com.jackdb.pgjava` and the Maven
groupId `com.jackdb.pgjava`, both inherited from the project's origin rather
than chosen. The project now controls the `org.postgresql` namespace, and a
PostgreSQL-native driver belongs under it.

The root package is a one-way door. It breaks every import in every downstream
consumer exactly once, and the chosen names are permanent in a way little else
in the codebase is. At `0.1.0-SNAPSHOT` with no published artifact and no
external consumers, the cost is at its structural minimum; after 1.0 and the
ADR-0020 API lockdown it is effectively unpayable.

The obvious move -- `com.jackdb.pgjava.core` to `org.postgresql.core`, and so on
-- is not available. `postgresql-client-pgjdbc-compat` deliberately ships pgjdbc's own
package names, and real pgjdbc (42.7.13) occupies 33 packages including
`org.postgresql.core`, `org.postgresql.jdbc`, and `org.postgresql.util`. Two
resolved modules exporting one package is a hard JPMS resolution error, and on
the classpath a split package silently shadows classes by jar order. ADR-0015
already records that real pgjdbc is on most classpaths whether the application
asked for it or not.

Controlling the namespace does not relax this. The obstacle is technical, not
political: pgjdbc jars already in the wild export those packages, and the JVM
does not care who is entitled to a name. The driver modules must stay
package-disjoint from pgjdbc so the two can coexist; the compat module is the
deliberate exception, because it replaces pgjdbc and can never co-reside with it.

## Decision

Adopt **`org.postgresql.client`** as the root for everything this project ships,
with each module owning exactly one segment beneath it, and move the Maven
coordinates to the `org.postgresql` groupId.

| module | artifactId | JPMS module | packages |
| --- | --- | --- | --- |
| protocol | `postgresql-client-protocol` | `org.postgresql.client.protocol` | `org.postgresql.client.protocol`, `.buffer`, `.framing`, `.message` |
| core | `postgresql-client` | `org.postgresql.client.core` | `org.postgresql.client.core`, `.auth`, `.codec`, `.transport` |
| jdbc | `postgresql-client-jdbc` | `org.postgresql.client.jdbc` | `org.postgresql.client.jdbc`, `.batch` |
| compat | `postgresql-client-pgjdbc-compat` | `org.postgresql.client.compat` | the unchanged `org.postgresql.*` mirror |

`client` is the word PostgreSQL's own documentation uses for this thing (libpq
is the C client library; "client applications", "client authentication"). It is
free in pgjdbc's namespace, carries no date, no vendor, and no implementation
detail, and reads correctly at depth:
`org.postgresql.client.protocol.message.DataRow`. It frames JDBC as one facade
over a client library rather than as the whole product, which is this project's
thesis.

`org.postgresql.client.*` is reserved against pgjdbc growing into it, and
pgjdbc's 33 packages are off-limits to us. That mutual reservation is what makes
the choice permanent rather than merely current.

The root package `org.postgresql.client` itself stays empty: core sits under
`.core` so that every module owns one segment and the migration stays a pure
prefix swap in which no class changes package. Promoting core's public API to
the root is deferred to N7.3, where it belongs alongside the `CoreConnection`
naming question and the `Pg` type prefix.

Consequential decisions, recorded so they are not relitigated:

- **Project renamed with the packages.** artifactIds become `postgresql-client*`
  and the module directories follow. The **checkout root stays `pg-java`**, so
  the reactor is `pg-java/postgresql-client/`. This is deliberate: local paths,
  IDE projects, and existing clones keep working.
- **The compat module is `org.postgresql.client.compat`**, not the `.pgjdbc` a
  mechanical rewrite produces. Its `org.postgresql.internal` package -- our own
  invention inside pgjdbc's namespace, referenced only from within the module and
  never exported -- folds into `org.postgresql.client.compat.internal`, so the
  module's footprint in pgjdbc's namespace matches pgjdbc's own package set
  exactly, with nothing invented.
- **System properties** move to `postgresql.client.claimPostgresqlScheme` and
  `postgresql.client.jdbc.autoRegister`. Pre-1.0, so no deprecated aliases.
- **Type names are untouched.** The `Pg` prefix stands; no class is renamed.
- **Wire statement-name prefixes stay `pgjava_s` / `pgjava_b`** for now. A later
  pass shortens them to single characters for wire efficiency; that change is
  server-observable and needs its own integration sweep.
- **The JDBC URL scheme is unaffected.** `jdbc:pg:` stands per ADR-0015.
- **Identifiers in earlier ADRs were rewritten in place.** Append-only protects
  the *decisions*, not the spelling of a class: ADR-0020 carries normative advice
  naming fully-qualified packages, which becomes unusable guidance once stale.
  Pre-migration ADRs therefore read in the new names, and their present tense is
  not a claim about history. Dated measurements and findings
  (`docs/benchmarks/`, `docs/reviews/`, `docs/reviews/cleanup-001.md`) keep the old
  names, because there the old name is the correct name.

## Consequences

- Every downstream import breaks once. There are no external consumers yet, so
  the cost is borne entirely inside this repo.
- The driver and real pgjdbc can still coexist on one classpath or module path,
  which is the property section 2 of the migration plan exists to preserve.
- `org.postgresql:postgresql-client` sits beside pgjdbc's
  `org.postgresql:postgresql` on Maven Central, which reads as intended: one
  namespace, two implementations, different names.
- The compat module's mirroring of `org.postgresql.*` is now a sanctioned
  alternate implementation rather than a shim in someone else's namespace. The
  README and ADR-0004's compatibility contract should describe it that way.
- GraalVM metadata lives at `META-INF/native-image/<groupId>/<artifactId>/`, so
  it moves with the coordinates at both directory levels. Two existing
  `NativeImageMetadataTest` classes guard the path and caught exactly this drift
  during the migration rehearsal.
- Migration mechanics, the rehearsal results, and the tooling pitfalls the
  rehearsal surfaced were tracked in a working plan and a one-shot migration
  script, both retired once the move landed.
