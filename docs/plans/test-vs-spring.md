# Plan: run Spring's integration test suites against our compat driver

Status: **not started.** A forward plan on the pattern of `test-vs-pgjdbc.md`
and `test-vs-hibernate.md` (both executed; see `compat-suites/`).

## Goal

Run Spring's own PostgreSQL integration tests -- unmodified, pulled from
arbitrary upstream git refs -- against our `postgresql-client-pgjdbc-compat` driver, and
produce a single consolidated report of what passed, failed, and was skipped.
No Spring source is copied into this repo, and no source in the Spring checkouts
is patched.

Inputs:

- upstream git refs for the targeted Spring projects (see scope below)
- our final compat jars (`postgresql-client`, `postgresql-client-jdbc`, `postgresql-client-pgjdbc-compat`)
- a target PostgreSQL server version

Output: one categorized, baselined report (aggregated across the targeted
projects), with a nonzero exit on new failures so it can gate CI.

## Scope: which "Spring"

"Spring" is several projects with different build tools. Running all of Spring
Framework is mostly not database work and would be low signal. Target the
DB-touching modules with the highest application relevance:

- Spring Data JDBC -- direct CRUD, dialect, and metadata against PG (Maven).
- Spring Data JPA -- exercises the driver through Hibernate underneath, adding
  Spring's repository and transaction layer on top (Maven).
- Spring Boot datasource / Testcontainers autoconfiguration tests -- connection
  pool setup, health checks, and datasource init against a real PG (Gradle).

Spring Framework's `spring-jdbc` module tests are an optional add-on if we want
lower-level `JdbcTemplate` coverage, but the three above give the best
signal-to-effort ratio and are the default scope.

## Why this is worth doing

This layer catches issues that only appear behind an abstraction: pool
integration, transaction and savepoint semantics, `DatabaseMetaData`-driven
dialect selection, generated keys through repositories, and datasource health
checks. These are exactly the surfaces real Spring applications depend on.

## Key difference from the pgjdbc harness

Spring's tests are written against Spring's API, not against `org.postgresql`
internals, so there is no compile-time exclusion problem -- this is a pure
runtime driver swap. The distinctive wrinkle here is the mixed build tools:
Spring Data modules are Maven, Spring Boot is Gradle, so the harness must apply
the shared driver-substitution primitive through both.

## Approach

An external, ephemeral harness reusing the shared GAV-shadow driver-substitution
primitive, applied per project through its native build tool, with results
merged into one report.

```
inputs: (per-project refs, compat jars, target PG version)
  1. clone each targeted Spring project @ its ref
  2. publish compat jars to a local Maven repo as
     org.postgresql:postgresql:<version> (GAV shadow) -- shared by all projects
  3. start a Postgres for the target version (plus Testcontainers wiring for
     Boot's container-based tests)
  4. run each project's PostgreSQL-profile tests with our driver:
       - Maven projects (Spring Data JDBC/JPA): -s settings.xml + forced version
       - Gradle projects (Spring Boot): --init-script dependency substitution
  5. aggregate JUnit results across projects -> one categorized, baselined report
```

### Driver substitution: one primitive, two build tools

The GAV-shadow primitive is the same as the Hibernate and jOOQ harnesses:
publish our compat jars to a local Maven repo under
`org.postgresql:postgresql:<matching-version>`. Apply it per build tool:

- Maven (Spring Data JDBC/JPA): a `settings.xml` pointing at the local repo plus
  a forced version property, so `org.postgresql:postgresql` resolves to our jars
  without editing the checkout.
- Gradle (Spring Boot): an `--init-script` using
  `resolutionStrategy.dependencySubstitution` to redirect the module to the same
  local repo.

Presenting our driver under the real coordinates and a plausible version matters
here too, because Spring Boot's datasource autoconfiguration and Hibernate's
dialect detection both inspect the driver and its reported version.

### Database provisioning

A working PG with a test db/user is enough for Spring Data JDBC/JPA. Spring
Boot's Testcontainers-based tests manage their own container lifecycle; the
harness supplies the target image tag so Boot spins up the right PG version.
Feature-absent tests assumption-skip and land in the report as "skipped."

### Consolidated report

Each targeted project emits JUnit XML; merge them into one report tagged by
project, with buckets:

- passed
- failed -- real compat gaps behind the Spring abstractions
- skipped (assumption) -- server or feature not present
- known-incompatible (deny-list) -- curated per-project tests that assume
  pgjdbc-specific behavior we do not reproduce, each with a reason

As with the Hibernate and jOOQ harnesses there is no "excluded (internal)"
bucket. Stamp the report with each project's ref, the PG version, and the compat
jar version, and add a baseline diff with a nonzero exit on new failures.

## Tasks

- [ ] S1. Harness skeleton: script taking (per-project refs, compat jars, PG
  version); shallow-clone each targeted Spring project at its ref; validate
  inputs.
- [ ] S2. GAV-shadow publisher: publish compat jars to a local Maven repo as
  `org.postgresql:postgresql:<version>`. (Shared primitive with Hibernate/jOOQ
  harnesses; reuse if already built.)
- [ ] S3. Maven override: `settings.xml` + forced version pinning
  `org.postgresql:postgresql` to the local repo for Spring Data JDBC/JPA.
- [ ] S4. Gradle override: `--init-script` dependency substitution pinning the
  same module for Spring Boot.
- [ ] S5. Database provisioning: start a Postgres for the target version; wire
  Testcontainers image tag for Boot's container-based tests.
- [ ] S6. Per-project test runs: execute the PostgreSQL-profile tests for Spring
  Data JDBC, Spring Data JPA, and Spring Boot datasource/autoconfig; capture
  JUnit XML per project.
- [ ] S7. Deny-list support: curated per-project known-incompatible tests with
  reasons, applied during aggregation.
- [ ] S8. Report aggregator: merge per-project results into passed / failed /
  skipped / known-incompatible, tagged by project, stamped with refs + PG
  version + compat version.
- [ ] S9. Baseline + CI gate: store a baseline, diff, exit nonzero on new
  failures.
- [ ] S10. Ephemeral container packaging: run the whole flow in a throwaway
  container; inputs are just the refs and the jars.
- [ ] S11. Optional scope add-on: Spring Framework `spring-jdbc` `JdbcTemplate`
  tests, behind a flag.
- [ ] S12. Documentation: scope rationale, usage, reading the merged report,
  updating baselines and deny-lists.
