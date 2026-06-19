# pg-java: A modern Java PostgreSQL driver

`pg-java` is a modern, PostgreSQL-specific database driver for the JVM.

## Goals

- **PostgreSQL-first.** The initial API is designed around PostgreSQL's wire
  protocol and feature set rather than the lowest-common-denominator constraints
  of JDBC. This lets us expose PostgreSQL's capabilities directly and idiomatically.
- **Eventually JDBC compliant.** A JDBC-compliant layer is a long-term goal, but
  it will be built on top of the native API rather than dictating its shape.
  We do not want to be bound by the historical warts of JDBC from day one.
- **Modern Java.** Written in plain Java targeting modern language features and
  runtimes.
- **Full featured.** Over time the driver aims to support the breadth of
  PostgreSQL functionality (extended query protocol, COPY, LISTEN/NOTIFY,
  binary formats, connection pooling, SSL/TLS, SCRAM authentication, and more).

## Status

Early development. The project is being scaffolded; there is no usable driver
code yet.

## Requirements

- **Build/runtime:** Java 17 or newer.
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
