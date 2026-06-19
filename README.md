# pg-java: A modern Java PostgreSQL driver

`pg-java` is a modern, PostgreSQL-specific database driver for the JVM.

## Goals

- **PostgreSQL-first.** The initial API is designed around PostgreSQL's wire
  protocol and feature set rather than the lowest-common-denominator constraints
  of JDBC. This lets us expose PostgreSQL's capabilities directly and idiomatically.
- **Eventually JDBC compliant.** A JDBC-compliant layer is a long-term goal, but
  it will be built on top of the native API rather than dictating its shape.
  We do not want to be bound by the historical warts of JDBC from day one.
- **Modern Java.** Written in plain Java targeting Java 21+. The driver is
  virtual-thread friendly: it uses simple, blocking-style code that does not pin
  carrier threads, so applications can run it on virtual threads without an
  async framework.
- **Streaming, pull-first.** The core query primitive is a pull cursor that
  reads one row at a time and never buffers the whole result set; list/`forEach`/
  map helpers are built on top.
- **Full featured.** Over time the driver aims to support the breadth of
  PostgreSQL functionality (extended query protocol, COPY, LISTEN/NOTIFY, binary
  formats, SSL/TLS, SCRAM authentication with channel binding, and more). It does
  not ship its own connection pool; instead it provides the lifecycle primitives
  that external pools (and the JDBC `DataSource`) need.

## Status

Early development. The project is being scaffolded; there is no usable driver
code yet. The implementation roadmap (phased, commit-by-commit) lives in
[docs/plans/overall.md](docs/plans/overall.md), which also defines the
"first useful JDBC release" minimum.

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
