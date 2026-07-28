# ADR-0015: JDBC URL scheme ownership and driver arbitration

Status: Accepted

## Context

Three artifacts in this project's orbit can answer a JDBC connect request:

- `postgresql-client-jdbc` (the native JDBC driver, `org.postgresql.client.jdbc.PgDriver`),
- `postgresql-client-pgjdbc-compat` (the drop-in shim providing `org.postgresql.Driver`
  over pg-java, the N4 deliverable),
- the real pgjdbc (`org.postgresql.Driver`), which is on most classpaths in the
  wild whether the application asked for it or not -- Flyway, Liquibase,
  Testcontainers-JDBC, Debezium, and many Spring starters drag it in
  transitively.

Today `PgDriver.acceptsURL` claims `jdbc:postgresql://`, the same prefix as
pgjdbc. When two registered drivers accept the same URL, `java.sql.DriverManager`
gives the connection to whichever registered first, which in practice is
classpath / `ServiceLoader` iteration order. The failure mode is not an error
but silently different semantics: the two drivers differ in observable behavior
(statement-promotion typing, `getMoreResults`, `getObject` classes, vendor
extensions), so an application can run against the wrong driver for months
without noticing, and a support report cannot be interpreted without knowing
jar ordering.

Detecting pgjdbc on the classpath at registration time and suppressing our own
registration was considered and rejected. It has a self-collision -- the compat
shim ships `org.postgresql.*` classes, so a `Class.forName` probe finds our own
jar -- and two structural problems: it is a one-shot decision (drivers can be
loaded after we decide, in app servers and plugin systems), and it probes the
wrong classloader (`DriverManager` filters drivers by the caller's classloader
per `getConnection`, which need not match what a static probe from our loader
sees).

Prior art: pgjdbc-ng took a distinct prefix (`jdbc:pgsql://`) outright, at the
cost of ecosystem tools not recognizing the URL. MariaDB Connector/J, after
years of colliding with MySQL Connector/J on `jdbc:mysql://`, settled on
claiming the contested prefix only under an explicit opt-in
(`permitMysqlScheme`). We adopt a combination.

## Decision

Give the native driver its own canonical URL scheme, and have it claim the
legacy `postgresql` scheme only by yielding arbitration, decided per connect
attempt against the `DriverManager` registry -- never by classpath probing at
registration time.

### Scheme ownership

- **`jdbc:pg://` is the canonical scheme of the native driver.** `PgDriver`
  accepts it unconditionally; no other driver in this project or in the
  ecosystem claims it. The URL grammar after the scheme is identical to the
  `jdbc:postgresql://` grammar already implemented (`host[:port][,host2...]/
  database?key=value...`), so the schemes are interchangeable prefixes over one
  parser. Documentation, examples, and error messages use `jdbc:pg://` as the
  recommended form.
- **`jdbc:postgresql://` belongs to whatever provides `org.postgresql.Driver`**
  -- the real pgjdbc or our compat shim; the native driver does not
  distinguish them. Yielding to the shim costs the user nothing (the shim
  delegates into pg-java core); yielding to real pgjdbc preserves the
  incumbent, so adding the pg-java jar to an existing application can never
  hijack its connections.
- The compat shim claims `jdbc:postgresql://` only, exactly as pgjdbc does. It
  never claims `jdbc:pg://`: an application using the native scheme has opted
  out of compatibility semantics.

### Arbitration (native driver, `postgresql` scheme only)

`PgDriver` always registers with `DriverManager` (static initializer +
`META-INF/services`, unchanged). The decision happens in `acceptsURL` and
`connect`, freshly on every call:

- For a `jdbc:pg://` URL: always accept.
- For a `jdbc:postgresql://` URL: consult the `claimPostgresqlScheme` setting
  (below). Under `auto`, scan the drivers currently registered with
  `DriverManager` for one whose implementation class is
  `org.postgresql.Driver`; if present, return `false` from `acceptsURL` and
  `null` from `connect` (the JDBC contract for "not my URL", which makes
  `DriverManager` continue to the next driver). If absent, accept.
- `acceptsURL` and `connect` apply identical logic, so tools that probe with
  `acceptsURL` see the same answer `getConnection` will act on.

Known limitation, accepted: `DriverManager.getDrivers()` is scoped to *its*
caller's classloader -- ours, when we call it -- which can differ from the
application's view in exotic classloader topologies. The per-connect registry
check is still strictly better than a startup classpath probe (it is
re-evaluated on every attempt and sees dynamically registered drivers), and the
explicit override below is the escape hatch for topologies where `auto`
guesses wrong.

### The `claimPostgresqlScheme` setting

A three-state connection property, also settable as the system property
`postgresql.client.claimPostgresqlScheme` (the system property wins for `acceptsURL`,
where no per-URL properties exist; a URL query parameter is honored in
`connect`):

- `auto` (default) -- yield as described above.
- `never` -- the native driver refuses `jdbc:postgresql://` unconditionally;
  only `jdbc:pg://` reaches it. For operators who want hard determinism.
- `always` -- the native driver accepts `jdbc:postgresql://` unconditionally.
  For trial users who want pg-java without touching URLs. Documented caveat:
  `always` restores the pre-ADR ambiguity when pgjdbc is also registered --
  `DriverManager` iteration order decides -- so exclusive routing still
  requires `never`/removal on one side or naming the driver class explicitly.

### Observability and explicit controls

- The first time per JVM that the native driver declines a
  `jdbc:postgresql://` URL under `auto`, it logs a single WARN naming the
  yielded-to driver class, the `claimPostgresqlScheme` property, and the
  `jdbc:pg://` alternative. Silence is the enemy here; the losing driver must
  say so once.
- `PgDriver` gains public `register()` / `deregister()` statics (pgjdbc
  parity) and honors `postgresql.client.jdbc.autoRegister=false` to suppress
  auto-registration entirely, giving operators a deterministic lever that does
  not depend on arbitration at all.
- The compat shim fails fast at class-initialization time if it detects that a
  *different* `org.postgresql.Driver` class is already loaded/registered
  (i.e., the real pgjdbc is co-present): duplicate `org.postgresql.*` trees on
  one classpath have undefined resolution order, so no arbitration can make
  that configuration safe. The error message says to remove one jar.

### What this does not change

`DataSource`-first configuration bypasses `DriverManager` entirely:
`PgSimpleDataSource`, HikariCP's `driverClassName`, and Spring's
`spring.datasource.driver-class-name` instantiate the driver class directly.
That remains the documented recommendation for production coexistence; URL
arbitration protects the `DriverManager` long tail.

## Consequences

- Adding pg-java to an existing pgjdbc application is safe by default: nothing
  is hijacked, and one WARN explains how to opt in. Conversely, a deliberate
  adopter whose classpath carries pgjdbc transitively is not silently served
  pgjdbc *if they use `jdbc:pg://`*; if they use the legacy scheme they get
  pgjdbc plus the WARN telling them why -- the residual surprise is loud, not
  silent.
- `jdbc:pg://` will not be auto-detected by ecosystem tools (Flyway, Liquibase,
  IDE wizards) until they learn the prefix; dialect detection via
  `DatabaseMetaData` product name ("PostgreSQL") is unaffected, so Hibernate
  and friends work. Tool support for the prefix is an ecosystem task tracked
  under N4/N7 documentation.
- Arbitration logic is confined to `PgDriver` (acceptsURL/connect) plus one
  shared scheme-parsing helper; `ConnectionStringParser` in core is untouched
  except for accepting the second scheme token. No protocol/core behavior
  changes.
- Tests to pin: scheme acceptance matrix for both drivers; `auto` yield when a
  fake `org.postgresql.Driver` is registered (registered dynamically
  mid-test, proving per-connect evaluation); `always`/`never` overrides via
  property and system property; the one-shot WARN; `register`/`deregister`;
  compat fail-fast against a stub duplicate driver class. The conformance
  matrix and README gain a "URL schemes and coexistence" section.
- Choosing `pg` accepts a small squatting risk on a generic token; no known
  JDBC driver uses `jdbc:pg:` today (pgjdbc-ng used `jdbc:pgsql:`), and the
  scheme is namespaced under `jdbc:` in practice. Revisit only if a collision
  materializes before 1.0; after 1.0 the scheme is frozen (N7.3).

Relates to ADR-0004 (compatibility contract), ADR-0006 (public API surface),
and the N4 drop-in milestone (`docs/plans/pgjdbc-wrapper.md`).
