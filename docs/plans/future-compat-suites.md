# Plan: the compat suites we have not built yet

Two suites past pgjdbc's and Hibernate's are worth running against
`postgresql-client-pgjdbc-compat`, and neither is started. The design is not
restated here: `test-vs-hibernate.md` is the template, and its shared primitive
-- publish our compat jars into a local Maven repo as
`org.postgresql:postgresql:<version>` (the GAV shadow), then run the upstream
project's own PostgreSQL tests unmodified against a baselined report -- carries
over to both. Write the full plan when one is picked up; until then this records
what each buys and what makes it awkward.

## jOOQ

Buys the two surfaces other suites barely reach. jOOQ's code generation
reflects a live schema through `DatabaseMetaData` and direct `pg_catalog`
queries, so it stresses our metadata and catalog behavior harder than anything
we run, and it runs before any test does. Its generated-code integration tests
then hammer `ResultSet`, the full type system (arrays, enums, ranges, JSON,
custom types) and bind handling. PostgreSQL is supported by the open-source
edition, so this path is reachable.

Awkward part: the run is two-phase. Codegen is a hard gate that must succeed
before the runtime tests execute at all, so a failure there has to be reported
distinctly from a test failure rather than as a wall of errors.

## Spring

Buys the issues that only appear behind an abstraction: pool integration,
transaction and savepoint semantics, `DatabaseMetaData`-driven dialect
selection, generated keys through repositories, datasource health checks. Scope
it to the DB-touching projects -- Spring Data JDBC, Spring Data JPA (which also
exercises us through Hibernate, with Spring's repository and transaction layer
on top), and Spring Boot's datasource/Testcontainers autoconfiguration tests.
Running Spring Framework whole is mostly not database work.

Awkward part: mixed build tools. Spring Data is Maven, Spring Boot is Gradle, so
the substitution primitive has to be applied twice (a `settings.xml` plus a
forced version property for Maven, an `--init-script` dependency substitution
for Gradle) and the results merged into one report.

## Neither has the pgjdbc harness's hardest problem

Both projects' tests are written against their own APIs, not against
`org.postgresql` internals, so there is no compile-time exclusion problem and no
test patching. Each is a pure runtime driver swap.
