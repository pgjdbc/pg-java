# pg-java: A modern Java PostgreSQL driver

`pg-java` is a modern, PostgreSQL-specific database driver for the JVM.

## Goals

- **PostgreSQL-first.** The initial API is designed around PostgreSQL's wire
  protocol and feature set rather than the lowest-common-denominator constraints
  of JDBC. This lets us expose PostgreSQL's capabilities directly and idiomatically.
- **Eventually JDBC compliant.** A JDBC-compliant layer is a long-term goal, but
  it will be built on top of the native API rather than dictating its shape.
  We do not want to be bound by the historical warts of JDBC from day one.
- **Modern Java.** Written in plain Java targeting Java 21+. Virtual threads let
  the driver use simple, blocking-style code that still scales to large
  connection counts, so we avoid heavyweight async frameworks.
- **Full featured.** Over time the driver aims to support the breadth of
  PostgreSQL functionality (extended query protocol, COPY, LISTEN/NOTIFY,
  binary formats, connection pooling, SSL/TLS, SCRAM authentication, and more).

## Status

Early development. The project is being scaffolded; there is no usable driver
code yet.

## Project layout

`pg-java` is a multi-module Maven project. A parent (aggregator) POM ties the
modules together. The planned modules are:

- **`pg-java-protocol`** - Low-level PostgreSQL wire protocol: serializing and
  deserializing frontend/backend messages and data types. No connection or I/O
  policy lives here, just the on-the-wire encoding. Has no dependency on the
  other modules.
- **`pg-java-core`** - The core driver. Connection management, authentication,
  TLS, the simple and extended query protocols, and the idiomatic
  PostgreSQL-first public API. Depends on `pg-java-protocol`.
- **`pg-java-jdbc`** - The JDBC layer (`java.sql.*`) implemented on top of the
  core driver. Depends on `pg-java-core`. This is a longer-term goal.

Module names are tentative and may change before the first release.

## Requirements

- **Build/runtime:** Java 21 or newer.
- **Build tool:** [Apache Maven](https://maven.apache.org/).

## Building

```sh
mvn clean install
```

## Contributing

See [AGENTS.md](AGENTS.md) for project conventions, architecture notes, and
guidance for both human and AI contributors.

## License

`pg-java` is released under the [PostgreSQL License](https://opensource.org/license/postgresql),
the same permissive license used by PostgreSQL itself.
