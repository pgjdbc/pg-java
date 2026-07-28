# GraalVM native-image support

pg-java is native-image friendly by construction: the core and protocol modules have
zero runtime dependencies, no JNI or `java.lang.foreign`/Panama, no bundled native
libraries, no serialization, and no XML parsing. Unix-domain sockets use the pure-JDK
`UnixDomainSocketAddress` + `SocketChannel`, and the I/O layer avoids `Selector`. The
only surfaces reachability analysis cannot see on its own are a handful of reflective /
dynamic-proxy entry points; the required metadata is shipped inside the jars so a typical
application needs no hand-written configuration.

## What ships, and why

Metadata lives under `META-INF/native-image/org.postgresql/<artifact>/` in each
module's `src/main/resources`, where `native-image` auto-discovers it. The first path
segment is the groupId (`org.postgresql`), not the root package -- `native-image` looks
up `<groupId>/<artifactId>`, so metadata filed anywhere else is simply never read.

`postgresql-client-jdbc`:

- `reflect-config.json` -- `org.postgresql.client.jdbc.PgDriver`'s no-arg constructor. The
  `DriverManager` `ServiceLoader` scan (`META-INF/services/java.sql.Driver`)
  instantiates the driver reflectively.
- `proxy-config.json` -- a `java.sql.Connection` JDK proxy. `PgPooledConnection`
  (`ConnectionPoolDataSource` / XA pooling) hands out the logical connection as a proxy.

`postgresql-client-pgjdbc-compat` (only needed if you use the `org.postgresql.*` compatibility shim):

- `reflect-config.json` -- `org.postgresql.Driver`'s no-arg constructor (same
  `ServiceLoader` reason).
- `resource-config.json` -- registers `org/postgresql/Driver.class` so the shim's
  duplicate-jar safety check (`getResources(...)`) still works in a native image.
- `proxy-config.json` -- the vendor proxies: `Connection`+`PGConnection`, and each of
  `Statement`/`PreparedStatement`/`CallableStatement` paired with `PGStatement`.

### What is strictly required vs defensive

Validated with an end-to-end `native-image` build on Oracle GraalVM 21.0.11 (each config
removed in turn, `--no-fallback`):

- **`resource-config.json` (compat) is strictly required.** A runtime
  `getResources("org/postgresql/Driver.class")` returns nothing in a native image unless
  the resource is registered; without it the duplicate-jar safety check silently no-ops.
  The pattern is deliberately **unconditional** -- a `condition.typeReachable` guard
  suppressed the embedding even when the guard type was reachable, so the resource must be
  registered outright.
- **The `reflect-config` and `proxy-config` entries are defensive.** On GraalVM 21 the
  `java.sql.Driver` `ServiceLoader` is auto-registered by the analysis, and both proxy
  sites pass a compile-time-literal `Class[]` that native-image constant-folds -- so the
  driver connects and the pooled/vendor proxies work even with these files removed. They
  are kept as belt-and-suspenders for older/other GraalVM versions and to stay correct if
  a proxy interface array ever stops being a literal. Removing them is safe on GraalVM 21
  but not recommended.

## What is NOT covered (opt-in class names)

Some connection knobs load a class named at runtime. Because the class is user-supplied,
its metadata cannot be shipped by the driver; register the class yourself if you use it:

- `socketFactory` connection property (`SocketFactories`).
- `authenticationPluginClassName` (native `PgDriver`) and the compat shim's
  `authenticationPluginClassName` adapter.
- A custom batch rewriter named via `rewriteBatchUsingMultipleValues` /
  `rewriteBatchUsingArrays`. The built-in rewriters do not use reflection and need no
  metadata.

## Verifying / regenerating

There is no native-image build in the default Maven reactor (it requires a GraalVM JDK
with `native-image` installed). Two guards keep the shipped metadata honest:

- `NativeImageMetadataTest` in both modules runs under a plain `mvn test`. It asserts the
  shipped JSON still names exactly the classes/interfaces the code uses (deriving the
  expected names from `.class` references, so a rename fails the test) and exercises each
  reflective/proxy operation on the JVM.
- The `postgresql-client-native-smoke` module is a build-only gate (like `postgresql-client-bench`; not
  published). Its `native-smoke` profile builds a native binary from a probe that
  discovers `PgDriver` via the `ServiceLoader`, builds the `Connection` proxy, and
  performs the compat `getResources` lookup, then runs it -- the binary exits non-zero if
  any shipped metadata is missing or not consumed, failing the build. The profile
  auto-activates on a GraalVM JDK (its `lib/svm` marker); a plain `mvn verify` on a
  non-GraalVM JDK only compiles the probe. CI runs it in a dedicated GraalVM job:

  ```sh
  ./mvnw -pl postgresql-client-native-smoke -am -DskipTests -DskipITs -Pnative-smoke verify
  ```

  Validated on Oracle GraalVM 21.0.11: green from the jar metadata alone, and confirmed
  to fail when the compat `resource-config.json` is broken.

To regenerate the reflection/proxy entries on a GraalVM JDK, run the app or test suite
under the tracing agent and merge the output:

```sh
java -agentlib:native-image-agent=config-merge-dir=src/main/resources/META-INF/native-image/org.postgresql/<artifact> ...
```

Note: the tracing agent records the resource *access* but native-image does not retain a
`.class` file as a loadable resource by default, so the compat `resource-config.json`
entry is hand-maintained rather than agent-generated.
