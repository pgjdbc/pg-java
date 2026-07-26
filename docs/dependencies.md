# Dependencies and license compatibility

pg-java is released under the [PostgreSQL License](https://opensource.org/license/postgresql),
a permissive BSD-style license. Every dependency is vetted before it is added; the protocol
module stays dependency-free and the core module takes only carefully chosen runtime
dependencies (ADR-0002, ADR-0004).

For redistribution only **runtime** dependencies need license compatibility with the
PostgreSQL License. Test-scope and build/plugin dependencies are not shipped in the
published artifacts and are listed here for completeness.

This file is the C0.7 license gate: it records the verification that the runtime
dependencies are PostgreSQL-License-compatible.

## Runtime dependencies (shipped)

`postgresql-client-protocol`: none (zero runtime dependencies, enforced by review).

`postgresql-client`:

| Dependency | Version | License | Compatible | Used from |
| --- | --- | --- | --- | --- |
| `com.ongres.scram:scram-client` | 3.4 | BSD-2-Clause | yes | Phase 8 (SCRAM auth) |
| `com.ongres.scram:scram-common` (transitive) | 3.4 | BSD-2-Clause | yes | via scram-client |
| `com.ongres.stringprep:saslprep` (transitive) | 2.4 | BSD-2-Clause | yes | via scram-client |
| `com.ongres.stringprep:stringprep` (transitive) | 2.4 | BSD-2-Clause | yes | via scram-client |
| `org.slf4j:slf4j-api` | 2.0.17 | MIT | yes | Phase 22 (logging API) |

Notes:

- The SCRAM artifact coordinates changed from the older `com.ongres.scram:client:2.1`
  to `com.ongres.scram:scram-client` in the 3.x line; 3.x is required for the
  channel-binding support used in C8.4. The whole runtime tree is four ongres jars,
  all BSD-2-Clause from a single vendor.
- The `scram-client` POM excludes `org.jetbrains:annotations`, so it does not become a
  transitive runtime dependency.
- SLF4J is the logging API only; no binding is bundled (ADR-0002). The protocol module
  stays log-free.

BSD-2-Clause and MIT are permissive and impose no terms incompatible with the PostgreSQL
License. Verified runtime dependencies are PostgreSQL-License-compatible.

## Test-scope dependencies (not shipped)

| Dependency | License | Purpose |
| --- | --- | --- |
| `org.junit.jupiter:junit-jupiter` | EPL-2.0 | unit + integration tests |
| `org.slf4j:slf4j-simple` | MIT | test log output against the SLF4J API |
| `org.testcontainers:postgresql` (added at C0.10) | MIT | integration tests, behind the `integration-tests` profile |

Property/fuzz testing uses plain JUnit with a seeded RNG; no dedicated property-testing
library is taken.

## Benchmark-tool dependencies (`postgresql-client-bench`, not shipped)

`postgresql-client-bench` is a build-only, non-published CLI application (like `postgresql-client-coverage`);
none of these are shipped in the driver artifacts. The JDBC driver under test is never a
dependency -- it is supplied externally at runtime and PostgreSQL-specific APIs are reached
reflectively. All three added dependencies are permissive:

| Dependency | License | Purpose |
| --- | --- | --- |
| `info.picocli:picocli` | Apache-2.0 | command-line parsing |
| `org.hdrhistogram:HdrHistogram` | BSD-2-Clause / CC0-1.0 | lock-free latency histograms |
| `org.testcontainers:testcontainers` (core) | MIT | the managed-server `--pg` mode |

Testcontainers pulls docker-java and Jackson transitively (both Apache-2.0), aligned by the
existing `testcontainers-bom`. A runtime-scope `org.slf4j:slf4j-simple` (MIT) provides the
logging binding docker-java expects; it is bench-only.

## Static-analysis dependencies (build-time only, not shipped)

| Dependency | Version | License | Scope | Why |
| --- | --- | --- | --- | --- |
| `org.jspecify:jspecify` | 1.0.0 | Apache-2.0 | `provided` | `@Nullable`/`@NullMarked`. CLASS retention, so absent at runtime. |
| `com.google.errorprone:error_prone_core` | 2.36.0 | Apache-2.0 | annotation processor path | Carries NullAway; all of its own checks are disabled. |
| `com.uber.nullaway:nullaway` | 0.12.3 | MIT | annotation processor path | Nullness checking (N1.9, `docs/static-analysis.md`). |

None of these reach a consumer. Error Prone and NullAway run only inside javac at build
time. JSpecify is `provided`, so it is absent from the published POM's runtime graph, and
its annotations are CLASS-retention, so they are never loaded.

`postgresql-client-protocol` declares `requires static transitive org.jspecify`. The
`static` is what preserves its zero-runtime-dependency guarantee (ADR-0002): a `requires
static` module is not needed to run. `ModuleDescriptorTest` enforces exactly that
distinction -- it rejects any non-static requires other than `java.base`.

Error Prone needs the Maven JVM to open some `jdk.compiler` internals, which is what
`.mvn/jvm.config` does. That file affects the build JVM only.

## Build / plugin dependencies (not shipped)

| Plugin | License | Purpose |
| --- | --- | --- |
| `maven-compiler-plugin` | Apache-2.0 | compilation |
| `maven-surefire-plugin` | Apache-2.0 | unit tests |
| `maven-failsafe-plugin` | Apache-2.0 | integration tests (`integration-tests` profile) |
| `maven-enforcer-plugin` | Apache-2.0 | build/dependency hygiene gate |
| `spotless-maven-plugin` | Apache-2.0 | formatting / ASCII-safe source check |
| `jacoco-maven-plugin` | EPL-2.0 | code coverage reports (unit + integration tests) |

## Adding a dependency

Any new dependency (runtime, test, or build) is manually vetted before it is added:
coordinates, version, license, transitive tree, and why it is needed. Update this file in
the same change.
