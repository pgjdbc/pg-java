# Plan: run jOOQ's integration test suite against our compat driver

Status: **not started.** A forward plan on the pattern of `test-vs-pgjdbc.md`
and `test-vs-hibernate.md` (both executed; see `compat-suites/`).

## Goal

Run jOOQ's own PostgreSQL integration tests -- unmodified, pulled from an
arbitrary jOOQ git ref -- against our `postgresql-client-pgjdbc-compat` driver, and
produce a single consolidated report of what passed, failed, and was skipped.
No jOOQ source is copied into this repo, and no source in the jOOQ checkout is
patched.

Inputs:

- a jOOQ git ref (branch, tag, or commit hash)
- our final compat jars (`postgresql-client`, `postgresql-client-jdbc`, `postgresql-client-pgjdbc-compat`)
- a target PostgreSQL server version

Output: one categorized, baselined report, with a nonzero exit on new failures
so it can gate CI.

## Why this is worth doing

jOOQ exercises two driver surfaces that other suites barely touch:

1. Code generation. jOOQ generates code by reflecting the live schema through
   `DatabaseMetaData` and direct `pg_catalog` queries. This is an unusually
   thorough stress test of our metadata and system-catalog behavior, and it runs
   before any test does.
2. Runtime. The generated-code integration tests hammer `ResultSet`, the full
   type system (arrays, enums, ranges, JSON, custom types), and bind-variable
   handling.

PostgreSQL is a jOOQ open-source-supported database, so the open-source edition
covers this path.

## Key difference from the pgjdbc harness

jOOQ's tests are written against jOOQ's API and its generated code, not against
`org.postgresql` internals, so there is no compile-time exclusion problem -- this
is a pure runtime driver swap. The distinctive wrinkle here is instead the
two-phase shape: code generation is a gate that must succeed before the runtime
tests can run at all.

## Approach

An external, ephemeral harness reusing the shared GAV-shadow driver-substitution
primitive, jOOQ's own schema DDL, and a two-phase run.

```
inputs: (jooq ref, compat jars, target PG version)
  1. clone jOOQ @ ref
  2. publish compat jars to a local Maven repo as
     org.postgresql:postgresql:<version> (GAV shadow)
  3. start a Postgres for the target version, load jOOQ's postgres test schema
     DDL (shipped in the checkout)
  4. phase A -- code generation: run jOOQ codegen against the live schema using
     our driver; treat failure here as a hard gate and report it distinctly
  5. phase B -- runtime tests: run the PostgreSQL integration test modules using
     our driver
  6. aggregate JUnit results (plus the codegen gate result) -> one categorized,
     baselined report
```

### Build tool and driver substitution

jOOQ builds with Maven. Use the shared GAV-shadow primitive: publish our compat
jars to a local Maven repo under `org.postgresql:postgresql:<matching-version>`
and pin jOOQ's PostgreSQL profile to resolve that version through Maven
dependency management. No checkout edits: drive it via `-s settings.xml`
pointing at the local repo plus a forced version property, so the change lives
outside the tree.

### Schema provisioning: reuse jOOQ's DDL

jOOQ ships the integration-test schema as per-database DDL scripts in the
checkout (the PostgreSQL variant of its test schema). Load those into the target
server rather than reconstructing them, so the schema stays correct across refs.
This DDL is deliberately broad (many types, constraints, routines) precisely so
codegen and the runtime tests get full coverage.

### The codegen gate

If phase A fails, no runtime tests can run, so a raw "0 passed" would be
misleading. Report the codegen result as its own first-class outcome: either
"codegen: ok" (proceed to phase B) or "codegen: failed" with the error, and in
the failed case surface it as the top-line result rather than an empty test
report.

### Consolidated report

Post-process JUnit XML into buckets, prefixed by the codegen gate:

- codegen -- ok / failed (hard gate; failure is the headline)
- passed
- failed -- real compat gaps in types, results, or binds
- skipped (assumption) -- server or feature not present
- known-incompatible (deny-list) -- curated tests that assume pgjdbc-specific
  behavior we do not reproduce, each with a reason

As with the Hibernate harness there is no "excluded (internal)" bucket. Stamp
the report with the jOOQ ref, PG version, and compat jar version, and add a
baseline diff with a nonzero exit on new failures.

## Tasks

- [ ] J1. Harness skeleton: script taking (jooq ref, compat jars, PG version);
  shallow-clone jOOQ at the ref; validate inputs.
- [ ] J2. GAV-shadow publisher: publish compat jars to a local Maven repo as
  `org.postgresql:postgresql:<version>`. (Shared primitive with Hibernate/Spring
  harnesses; reuse if already built.)
- [ ] J3. Maven settings/override: `settings.xml` plus forced version property
  that pins `org.postgresql:postgresql` to the local repo without editing the
  checkout.
- [ ] J4. Schema provisioning: start a Postgres for the target version and load
  jOOQ's PostgreSQL test-schema DDL from the checkout.
- [ ] J5. Phase A codegen run: run jOOQ code generation against the live schema
  with our driver; capture success/failure and errors as a gate result.
- [ ] J6. Phase B runtime run: execute the PostgreSQL integration test modules
  with our driver; capture JUnit XML.
- [ ] J7. Deny-list support: curated known-incompatible tests with reasons,
  applied during aggregation.
- [ ] J8. Report aggregator: codegen gate + passed / failed / skipped /
  known-incompatible, stamped with ref + PG version + compat version.
- [ ] J9. Baseline + CI gate: store a baseline, diff, exit nonzero on new
  failures.
- [ ] J10. Ephemeral container packaging: run the whole flow in a throwaway
  container; inputs are just the ref and the jars.
- [ ] J11. Documentation: usage, the two-phase model, reading the report,
  updating the baseline and deny-list.
