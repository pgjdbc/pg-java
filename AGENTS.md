# AGENTS.md

Guidance for AI agents and human contributors working in this repository.

## Project overview

`pg-java` is a modern, PostgreSQL-specific database driver for the JVM. The
near-term focus is a clean, idiomatic, PostgreSQL-native API. JDBC compliance is
a long-term goal that will be layered on top of the native API. JDBC must not
dictate the shape of the core driver. Avoid leaking JDBC abstractions
(`java.sql.*`) into the core; keep them confined to a future JDBC adapter module.

## Tech stack and requirements

- **Language:** Plain Java. No Kotlin, Scala, or other JVM languages.
- **Java version:** 21+ required to build and run. Prefer modern language
  features (records, sealed types, pattern matching, `var`, text blocks,
  enhanced switch) where they improve clarity. Virtual threads are a first-class
  tool: the I/O layer uses blocking-style code that runs on virtual threads
  rather than an async/event-loop framework. Do not hold a `synchronized`
  monitor across a blocking I/O call (use `ReentrantLock`) so virtual threads are
  never pinned to carrier threads.
- **Build tool:** Apache Maven. The build must work with a plain `mvn` invocation.
- **Dependencies:** Keep runtime dependencies minimal, ideally zero for the
  core driver. The driver talks the PostgreSQL wire protocol directly. Test-only
  and build-time dependencies are fine.

## Build and test

```sh
mvn clean install     # full build + tests
mvn test              # run tests
mvn compile           # compile only
```

- All code must compile and all tests must pass before a change is considered done.
- Add tests for new functionality. Prefer fast, deterministic unit tests; use
  integration tests (against a real PostgreSQL) where protocol behavior matters.

### Parallel test execution

Tests run in parallel to keep the suite fast:

- **Class-level JUnit parallelism** is enabled in every module via
  `src/test/resources/junit-platform.properties`: test *classes* run
  concurrently, but methods within a class stay on a single thread. The
  integration tests share one PostgreSQL container (`AbstractPostgresIT`) and
  are isolation-safe across classes, so a new `*IT` needs no special handling.
- **Integration tests** (`*IT`) run under the `integration-tests` profile:
  `mvn verify -Pintegration-tests`. By default they start a Testcontainers
  PostgreSQL (`-Dpg.it.image` picks the image). Set `-Dpg.it.host` to skip
  Docker and run against an already-running server instead; `-Dpg.it.port`
  (5432), `-Dpg.it.user` (postgres), `-Dpg.it.password` (postgres), and
  `-Dpg.it.database` (postgres) fill in the rest. The special-purpose harnesses
  (TLS, PgBouncer, auth, unix socket) provision their own containers and are
  skipped entirely when `pg.it.host` is set.
- **Reactor parallelism** (`-T 1C`) is set in `.mvn/maven.config`, so `mvn`
  builds modules in parallel by default. Force a serial build with `-T 1`.
- Any test that mutates **process-global JVM state** (the JDBC `DriverManager`
  registry, the default `Locale`/`TimeZone`, system properties) must be marked
  `@Isolated` so it does not run alongside other classes. Prefer designing
  tests to avoid global mutation in the first place.

## Conventions

- **Plaintext ASCII only.** Use only plain ASCII characters in all source files,
  documentation, comments, and commit messages. No em-dashes, en-dashes, curly
  quotes, arrows, or other non-ASCII characters.
- **Formatting:** Follow standard Java conventions (4-space indentation, braces
  on the same line). Keep the style consistent with surrounding code.
- **Naming:** Clear, descriptive names. Public API names should read naturally
  for PostgreSQL users and need not mirror JDBC terminology.
- **Packages:** Root package is `com.jackdb.pgjava` (subject to change before
  first release; confirm before assuming).
- **Nullability and immutability:** Prefer immutable types and explicit handling
  of optional values. Make illegal states unrepresentable where practical.
- **Errors:** Surface PostgreSQL errors with full fidelity (SQLSTATE, message,
  detail, hint, position). Do not swallow protocol-level detail.
- **Comments:** Comment the why, not the what. Match the comment density of
  surrounding code.

## Module layout

`pg-java` is a multi-module Maven project. A parent (aggregator) POM ties the
modules together; each module is built and versioned as part of the reactor.
The planned modules (names are tentative until the first release) are:

- **`pg-java-protocol`** - Low-level wire protocol. Encode/decode PostgreSQL
  frontend/backend messages and on-the-wire data type representations. Pure
  serialization; no sockets, connection state, or I/O policy. No dependency on
  the other modules.
- **`pg-java-core`** - The core driver, built on `pg-java-protocol`. Connection
  management, authentication (incl. SCRAM), TLS, the simple and extended query
  protocols, COPY, LISTEN/NOTIFY, and the idiomatic PostgreSQL-first public API.
- **`pg-java-jdbc`** - The JDBC adapter (`java.sql.*`) implemented on top of
  `pg-java-core`. A longer-term goal.

Dependencies flow strictly in one direction: `pg-java-jdbc` -> `pg-java-core`
-> `pg-java-protocol`. Do not introduce reverse or cyclic dependencies. Keep
JDBC abstractions out of `pg-java-protocol` and `pg-java-core`; they belong only
in `pg-java-jdbc`.

## Working in this repo

- Make focused changes; do not introduce code unrelated to the task at hand.
- Do not add license headers, CI configuration, or scaffolding unless asked.
- When introducing a new dependency or a structural decision (module layout,
  package naming, async vs. blocking I/O), call it out explicitly rather than
  deciding silently.
- Update this file and the README when project-wide conventions or goals change.

## License

`pg-java` is released under the [PostgreSQL License](https://opensource.org/license/postgresql).
Contributions are accepted under the same license.
