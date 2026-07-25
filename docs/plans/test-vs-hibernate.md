# Plan: run Hibernate ORM's test suite against our compat driver

## Goal

Run Hibernate ORM's own integration test suite -- unmodified, pulled from an
arbitrary Hibernate git ref -- against our `postgresql-client-pgjdbc-compat` driver, and
produce a single consolidated report of what passed, failed, and was skipped.
No Hibernate source is copied into this repo, and no source in the Hibernate
checkout is patched.

Inputs:

- a Hibernate ORM git ref (branch, tag, or commit hash)
- our final compat jars (`postgresql-client`, `postgresql-client-jdbc`, `postgresql-client-pgjdbc-compat`)
- a target PostgreSQL server version

Output: one categorized, baselined report, with a nonzero exit on new failures
so it can gate CI.

## Why this is worth doing

Hibernate is the most demanding real-world consumer of a JDBC driver's harder
surfaces: `DatabaseMetaData` (version and feature detection), type mappings,
batched DML, generated keys, sequences and identity, LOBs, and the
`PostgreSQLDialect` code paths. If our compat driver passes Hibernate's `pgsql`
profile, it behaves like pgjdbc where it matters most to application code.

## Key difference from the pgjdbc harness

Hibernate's tests are written against Hibernate's own API, not against
`org.postgresql` internals. There is therefore no compile-time exclusion
problem -- nothing in the test tree reaches into our internals, so nothing fails
to compile. This is a pure runtime driver swap: substitute the driver on the
classpath, run the suite, read the results. Failures map directly to
application-visible compat gaps. That makes this harness meaningfully simpler
than the pgjdbc one.

## Approach

An external, ephemeral harness that reuses the shared driver-substitution
primitive (see below) and Hibernate's own database profile.

```
inputs: (hibernate ref, compat jars, target PG version)
  1. clone hibernate-orm @ ref
  2. publish compat jars to a local Maven repo as
     org.postgresql:postgresql:<version> (GAV shadow)
  3. start a Postgres for the target version
  4. run Hibernate's Gradle test task with -Pdb=pgsql, driving the pgsql
     profile at our shadowed driver via an --init-script that:
       - forces the org.postgresql:postgresql module to resolve our jars
       - points the JDBC URL / credentials at the container
  5. aggregate JUnit results -> one categorized, baselined report
```

### Driver substitution: the GAV-shadow primitive

Hibernate's `pgsql` profile (in `gradle/databases.gradle`) pulls
`org.postgresql:postgresql` from Maven and sets the JDBC URL, driver class, and
`PostgreSQLDialect`. To swap in compat, publish our three compat jars to a local
Maven repo under the coordinates `org.postgresql:postgresql:<matching-version>`,
then force the profile to resolve that version. The GAV-shadow approach is
preferred over a raw classpath swap because Hibernate's dialect auto-detection
can key off the driver artifact and reported version; presenting our driver
under the same coordinates and a plausible version keeps that path honest. This
same primitive is shared by the jOOQ and Spring harnesses.

### Injection point: a Gradle init script

As with the pgjdbc harness, a `gradle --init-script` reconfigures the build
without editing the checkout: it pins the `org.postgresql:postgresql`
resolution to our local repo via `resolutionStrategy.dependencySubstitution`
(or a forced version), and injects the container's JDBC URL and credentials so
the `pgsql` profile targets our server.

### Database provisioning

Simpler than pgjdbc: Hibernate needs a working PG with a test db and user, plus
a small number of extensions/types the suite touches. A plain container or
Testcontainers instance for the target version is enough. Tests whose feature
is absent will assumption-skip and land in the report as "skipped."

### Consolidated report

Post-process the JUnit XML into buckets:

- passed
- failed -- real ORM-level compat gaps, the signal we care about
- skipped (assumption) -- server or feature not present
- known-incompatible (deny-list) -- a small curated set of tests that assume
  driver internals or pgjdbc-specific quirks we deliberately do not reproduce,
  each with a recorded reason

Note there is no "excluded (internal)" bucket here, unlike the pgjdbc harness,
because there is no compile-time exclusion. Stamp the report with the Hibernate
ref, PG version, and compat jar version, and add a baseline diff with a nonzero
exit on new failures.

## Tasks

- [x] H1. Harness skeleton: script taking (hibernate ref, compat jars, PG
  version); shallow-clone hibernate-orm at the ref; validate inputs.
- [x] H2. GAV-shadow publisher: build/locate the compat jars and publish them to
  a local Maven repo as `org.postgresql:postgresql:<version>`. (Shared primitive
  with jOOQ/Spring harnesses.)
- [x] H3. Gradle init script: force `org.postgresql:postgresql` to our local
  repo and inject JDBC URL + credentials for the `pgsql` profile.
- [x] H4. Database provisioning: start a Postgres for the target version with the
  db/user/extensions Hibernate's suite expects.
- [x] H5. Test run: execute Hibernate's Gradle test with `-Pdb=pgsql` under the
  init script; capture JUnit XML.
- [x] H6. Deny-list support: curated list of known-incompatible tests with
  reasons, applied during aggregation (not source exclusion).
- [x] H7. Report aggregator: post-process into passed / failed / skipped /
  known-incompatible, stamped with ref + PG version + compat version.
- [x] H8. Baseline + CI gate: store a baseline, diff, exit nonzero on new
  failures.
- [x] H9. Ephemeral container packaging: run the whole flow in a throwaway
  container; inputs are just the ref and the jars.
- [x] H10. Documentation: usage, reading the report, updating the baseline and
  deny-list.
