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
- **Java version:** 17+ required to build and run. Prefer modern language
  features (records, sealed types, pattern matching, `var`, text blocks,
  enhanced switch) where they improve clarity.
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

## Architecture notes

The intended layering (to be built out incrementally):

1. **Wire protocol layer:** encode/decode PostgreSQL frontend/backend messages.
2. **Connection layer:** startup, authentication (incl. SCRAM), TLS, the
   simple and extended query protocols, COPY, LISTEN/NOTIFY.
3. **Native public API:** the idiomatic, PostgreSQL-first surface contributors
   and the README describe.
4. **JDBC adapter** (future, separate module): `java.sql.*` implemented on top
   of the native API.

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
