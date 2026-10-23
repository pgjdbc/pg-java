# pgjdbc Wrapper / Drop-in Compatibility Plan

Status: **largely executed.** The boxes below were reconciled against the shipped
code on 2026-07-28 (they were not maintained as the work landed): of the 84 then-open
items, 50 are done, 20 done with a noted gap, 12 not done, 2 unverified. The real parity
metric remains the pgjdbc suite burn-down (N4.7) in [`overall.md`](overall.md)
and `compat-suites/pgjdbc/KNOWN-FAILURES.md`; the largest genuine gaps are the
two deliverable docs (W-A6 property matrix, W-H5 triage matrix), suite CI
wiring (W-H6), `service=` resolution (W-B4), and the Tier 2-3 properties that
are still warn+drop with no core knob.


This is the step-by-step plan to grow `postgresql-client-pgjdbc-compat` from the current
minimal `org.postgresql.Driver` shim into a **drop-in replacement for pgjdbc**:
an application (or test suite) compiled against `org.postgresql.*` should run
unchanged against pg-java by swapping the jar on the classpath.

It follows the conventions of [`overall.md`](overall.md): every `Wn.m` item is
intended to be one atomic commit; `(epic)` items subdivide; annotations are
`(no tests)`, `(unit)`, `(it)`. Plaintext ASCII only; no AI attribution in
commits.

## How to use this document

- Work top-to-bottom within a workstream; workstreams A-D are load-bearing for
  everything else and should land first.
- Each property/class is tagged with a **mapping target** in our stack and a
  **status**: `MAP` (pure shim translation onto an existing core/JDBC knob),
  `CORE` (needs a new core capability or parser key first), `SHIM` (needs new
  code in the compat module), `OOS` (out of scope -- emulate-or-error).
- Update checkboxes as commits land.

---

## 1. What "drop-in replacement" means here

Three concentric compatibility rings, in priority order:

1. **Wire/driver-manager ring.** `Class.forName("org.postgresql.Driver")` works;
   `DriverManager.getConnection("jdbc:postgresql://...", props)` returns a
   working connection; the same URLs and the same property *names/values* pgjdbc
   accepts are accepted (or fail with a clear, documented error rather than
   silently misbehaving). This ring is mostly done.
2. **Standard JDBC ring.** Everything reachable through `java.sql.*`/`javax.sql.*`
   behaves as pgjdbc users expect (already largely covered by `postgresql-client-jdbc`).
   The compat module just re-exposes it under `org.postgresql.ds.*` /
   `org.postgresql.xa.*` package names where code imports those directly.
3. **Vendor-extension ring.** The `org.postgresql.*` public API that apps and the
   pgjdbc test suite import directly: `PGConnection`, `PGStatement`,
   `PGResultSetMetaData`, `PGNotification`, `PGProperty`, `PGobject` and its
   subclasses (geometric, `PGInterval`, `PGmoney`...), `PSQLException`/`PSQLState`,
   `LargeObjectManager`, `CopyManager`, the `org.postgresql.ds`/`xa`/`replication`
   packages. This is the bulk of the remaining work.

**Definition of done:** the upstream pgjdbc JDBC test suite compiles against our
compat jar (no pgjdbc jar on the classpath) and we publish a triage matrix
(pass / pass-with-limitation / deliberately-divergent / unsupported) for every
test class, mirroring C23.15.

## 2. Current state (commit e090f35)

The module `postgresql-client-pgjdbc-compat` currently provides:

- `org.postgresql.Driver` implementing `java.sql.Driver`, auto-registered via
  `META-INF/services`, with a static block that **deregisters the native
  `PgDriver`** and delegates to a retained `PgDriver NATIVE` instance.
- `PGJDBC_TO_CORE`: a 22-entry property-name translation map.
- `translateUrl` / `translateProperties`: rewrite query-string and `Properties`
  names; **unsupported names are silently dropped**.
- `getPropertyInfo`, version passthrough, `jdbcCompliant()=false`,
  `getParentLogger` throws.
- `DriverTest` (unit) for URL/property translation and native-driver supplanting.

Gaps versus a true drop-in: most pgjdbc properties dropped silently; no
`org.postgresql.*` vendor classes; no `PGProperty`; no `PGobject`/geometric
types; no extension APIs (`LargeObjectManager`, `CopyManager`, notifications);
no `org.postgresql.ds`/`xa` datasource classes; no `PSQLException`/`PSQLState`;
no test-suite harness; silent property drops violate "fail clearly".

## 3. Strategy and cross-cutting decisions

### 3.1 Translation layer, not a fork

The compat module is a **thin adapter** over `postgresql-client-jdbc` + `postgresql-client`. It
adds no protocol or executor logic. Where a pgjdbc feature needs behavior we
lack, the fix lands in core/jdbc (tagged `CORE`) and the shim only maps onto it.
This keeps the native driver the product and the compat layer a re-spelling.

### 3.2 Property translation: where each knob is applied

Three sinks for a translated property, in order of preference:

1. **Core connection-string key** (`ConnectionStringParser` already accepts it):
   translate the name and forward. Cheapest.
2. **Core builder field with no parser key yet** (`socketTimeout`, `loginTimeout`,
   `queryTimeout`, `cancelTimeout`, `codecs`, `sizeLimits`): EITHER add the parser
   key in core (preferred, tagged `CORE`, benefits the native driver too) OR have
   the shim stop round-tripping through a URL string and instead build a
   `PgConnectionConfig.Builder` programmatically. **Decision:** add the missing
   parser keys to core (one commit, W-A0) so both drivers gain them and the shim
   stays string-based.
3. **Shim-side emulation** (`readOnly` -> post-connect `SET`/`Connection.setReadOnly`,
   `tcpKeepAlive` -> core socket option): handled in the compat layer or a small
   core knob. `currentSchema` started here too, folded into `options`; it is now a
   plain mapping to a `search_path` startup parameter (see 3.3).

### 3.3 Unknown / unsupported property policy (replaces silent drop)

Replace "drop silently" with a **three-bucket policy**, driven by a single
classification table:

- **Mapped:** translated and forwarded.
- **Known-but-unsupported** (e.g. `gssEncMode=require`, `loggerLevel`): drop, but
  emit a one-time SLF4J `WARN` naming the property and that it is ignored;
  optionally fail iff a strict-compat flag is set. Never forward as a bogus
  server runtime parameter.
- **Unknown:** preserve pgjdbc behavior. pgjdbc treats unknown URL params as an
  error in `parseURL` only under some paths; practically it ignores them. We warn
  and drop, matching libpq-style leniency, and document it.

This bucket policy is itself a deliverable (W-A1) because the test suite asserts
on `getPropertyInfo` and on rejection of bad values.

### 3.4 Package/version identity

pgjdbc reports `getMajorVersion`/`getMinorVersion` and a `Driver.getVersion()`
string that some code parses. Decide a reported version: expose a pgjdbc-shaped
version (e.g. emulate "42.x") via a compat constant, distinct from pg-java's own
version, because frameworks (Hibernate dialect autodetect, Flyway) branch on it.
Tracked in W-C and W-I.

---

## Workstream A -- Connection properties (priority-ordered)

Properties are grouped into priority tiers. Within a tier, order is the
implementation order. The "target" column names the core key/field; "status" is
MAP/CORE/SHIM/OOS per section 1.

### A0 -- Core parser keys for already-supported builder fields `(CORE)`

- [x] **W-A0** Add `ConnectionStringParser` keys (and `PG*` env where pgjdbc has
  one) for the four timeout builder fields that exist but are unparsed:
  `socketTimeout` (sec), `loginTimeout` (sec), `cancelSignalTimeout`->`cancelTimeout`
  (sec), plus `tcp_keepalive`/`tcp_nodelay` socket options if core exposes them.
  Lands in core so the native driver benefits too. (unit) *(2026-07-28: partial -- no tcp_keepalive/tcp_nodelay parser key; socket opts hardcoded)*

### A1 -- Property classification table + warn-on-drop `(SHIM)`

- [x] **W-A1** Replace `PGJDBC_TO_CORE` with a richer table: each pgjdbc property
  maps to `{coreName | EMULATE | UNSUPPORTED}`, a value-translator (for enums
  whose spellings differ), and a description for `getPropertyInfo`. Implement the
  three-bucket policy (3.3) with one-time WARN logging. (unit)

### Tier 0 -- already mapped (verify + value-translate)

These names already appear in `PGJDBC_TO_CORE`. Action: confirm value spellings
match core enums and add value translation where they differ.

- [x] user, password (MAP)
- [x] PGDBNAME -> dbname, PGHOST -> host, PGPORT -> port (MAP)
- [x] ssl, sslmode, sslrootcert, sslcert, sslkey, sslpassword (MAP)
- [x] ApplicationName/applicationName -> application_name (MAP)
- [x] connectTimeout -> connect_timeout (MAP)
- [x] channelBinding -> channel_binding (MAP)
- [x] **preferQueryMode** -> preferQueryMode (MAP, **value-translate**): pgjdbc
  values are `simple|extended|extendedForPrepared|extendedCacheEverything`; core
  accepts `simple|extended|extended-for-prepared|unnamed-only`. Map
  `extendedForPrepared`->`extended-for-prepared`; decide mapping for
  `extendedCacheEverything` (closest: `extended` with cache on) and document.
- [x] defaultRowFetchSize, prepareThreshold, preparedStatementCacheQueries (MAP)
- [x] **autosave** -> autosave (MAP, **value-check**): pgjdbc adds `conservative`;
  core has only `never|always`. Map `conservative`->`always` (documented
  approximation) or add `CONSERVATIVE` to core (`CORE`). Decide in W-A2.
- [x] targetServerType, loadBalanceHosts, options (MAP)

### Tier 1 -- high priority, core already supports `(mostly MAP)`

The 80% of real-world configs. Land these first after A0/A1.

- [x] **W-A2** `socketTimeout` -> `socketTimeout` (MAP, needs W-A0).
- [x] `loginTimeout` -> `loginTimeout` (MAP, needs W-A0).
- [x] `cancelSignalTimeout` -> `cancelTimeout` (MAP, needs W-A0).
- [x] `protocolVersion` -> `protocolVersion` (MAP, **value-translate**): pgjdbc
  uses `3`; core uses `3.0|3.2|latest`. Map `3`->`3.0`; reject others with a
  clear message or map forward.
- [x] `stringtype` -> `stringtype` (MAP): `unspecified|varchar`, identical.
- [x] `sslnegotiation` -> `sslnegotiation` (MAP): `postgres|direct`, identical.
- [x] `sslrootcert`/`sslcert`/`sslkey`/`sslpassword`/`sslcrl` already (MAP); add
  `sslmode` aliasing of pgjdbc-only nuance where `ssl=true` implies verify-full. *(2026-07-28: partial -- sslcrl absent from PgPropertyMappings, warn-dropped though core accepts it)*
- [x] `currentSchema` -> MAP to a `search_path` startup parameter, as pgjdbc sends
  it. It was first folded into `options=-c search_path=<v>`, which the server
  splits on whitespace, so the value could carry further `-c` settings and
  `app, public` was rejected.
- [x] `readOnly` + `readOnlyMode` -> EMULATE: set JDBC read-only / issue
  `SET default_transaction_read_only`; map `readOnlyMode=always|ignore|transaction`
  semantics (SHIM/CORE). *(2026-07-28: partial -- readOnlyMode unsupported, no always/ignore/transaction semantics)*
- [x] `assumeMinServerVersion` -> EMULATE/CORE: pgjdbc uses it to skip a
  round-trip and gate features; map to a core capability hint or drop+WARN.
- [x] `gssEncMode` -> partial: accept `disable`/`allow`/`prefer` as no-ops where
  they do not force GSS; `require` is UNSUPPORTED (clear error, ADR-0004). (SHIM)

### Tier 2 -- common, needs small core/jdbc work `(MAP+CORE)`

- [ ] **W-A3** `tcpKeepAlive`, `tcpNoDelay` -> core socket options (CORE if not
  already a config knob; the socket transport sets TCP options but may not be
  config-driven). *(2026-07-28: not landed)*
- [x] `reWriteBatchedInserts` -> CORE/jdbc: multi-row INSERT rewrite in the JDBC
  batch path. Until implemented: WARN+drop (batching still works unrewritten).
- [x] `escapeSyntaxCallMode` (`select|callIfNoReturn|call`) -> jdbc
  `PgCallableStatement` behavior knob (CORE/jdbc).
- [x] `binaryTransfer`, `binaryTransferEnable`, `binaryTransferDisable` ->
  core result-format policy by OID (CORE; core has conservative binary policy but
  may not accept per-OID enable/disable lists). Until then: WARN+drop. *(2026-07-28: partial -- warn+drop only, no per-OID result-format policy)*
- [x] `sendBufferSize`, `receiveBufferSize` -> core socket buffer sizes (CORE) or
  WARN+drop.
- [ ] `maxResultBuffer` -> core `SizeLimits.maxMessageLength`-ish mapping (CORE). *(2026-07-28: not landed)*
- [ ] `unknownLength` -> jdbc metadata `columnDisplaySize` default for `unknown`
  types (jdbc). *(2026-07-28: not landed)*
- [ ] `disableColumnSanitiser` -> jdbc result-set label lowercasing toggle (jdbc). *(2026-07-28: not landed)*
- [ ] `hideUnprivilegedObjects` -> `PgDatabaseMetaData` catalog query filter
  (jdbc). *(2026-07-28: not landed)*

### Tier 3 -- caches, metadata, adaptive fetch `(jdbc/CORE)`

- [ ] **W-A4** `preparedStatementCacheSizeMiB` -> core cache memory budget (core
  has `preparedStatementCacheQueries` count; add MiB budget mapping; CORE). *(2026-07-28: not landed)*
- [x] `databaseMetadataCacheFields`, `databaseMetadataCacheFieldsMiB` -> jdbc
  metadata field cache (jdbc) or WARN+drop.
- [x] `adaptiveFetch`, `adaptiveFetchMinimum`, `adaptiveFetchMaximum` ->
  jdbc/core adaptive fetch sizing (CORE) or WARN+drop (fixed fetch still works).
- [ ] `cleanupSavepoints` -> core autosave savepoint cleanup behavior (CORE/jdbc). *(2026-07-28: not landed)*
- [x] `logServerErrorDetail` -> error-field redaction toggle (jdbc/core). *(2026-07-28: partial -- behavior implemented (ServerErrorRedaction) but still classified unsupported, spurious warning)*

### Tier 4 -- logging, GSS, niche `(mostly OOS / WARN+drop)`

- [x] **W-A5** `loggerLevel`, `loggerFile` -> WARN+drop: we log via SLF4J, not
  j.u.l. Document the SLF4J equivalent.
- [x] `logUnclosedConnections` -> map to core leak-detection policy if present,
  else WARN+drop.
- [x] `gsslib`, `jaasApplicationName`, `jaasLogin`, `kerberosServerName`,
  `useSpnego`, `gssResponseTimeout`, `gssEncMode=require` -> OOS (GSS/Kerberos,
  ADR-0004); clear "unsupported authentication mechanism" error. *(2026-07-28: partial -- only gssEncMode=require errors; the rest warn+drop instead of erroring)*
- [x] `sslfactory`, `sslfactoryarg`, `sslhostnameverifier`,
  `sslpasswordcallback` -> map `sslfactory` to core custom `SSLSocketFactory`
  where the class is loadable (SHIM reflection); others WARN+drop or map to
  `SslConfig` hooks. *(2026-07-28: partial -- sslfactory reflection-mapping not done; all warn+drop)*
- [x] `xmlFactoryFactory` -> jdbc SQLXML factory hook or WARN+drop.
- [x] `replication` -> gates replication connection mode (depends on W-F
  replication; until then OOS).
- [x] `localSocketAddress`, `hostRecheckSeconds`, `groupStartupParameters`,
  `ApplicationName` casing variants, `options` merge precedence -> case-by-case.

### A-deliverable: the complete property matrix

- [ ] **W-A6** Generate `docs/pgjdbc-property-matrix.md` from the classification
  table: every `PGProperty` name, our mapping, status, and divergence notes. This
  doc is the contract and is checked in CI against `PGProperty` (W-C2). (no tests) *(2026-07-28: not landed)*

---

## Workstream B -- JDBC URL compatibility

pgjdbc accepts these URL shapes; ensure each parses and routes correctly.

- [x] **W-B1** Confirm/extend accepted forms (currently the native `PgDriver`
  accepts `jdbc:postgresql:` and `jdbc:postgres:`; pgjdbc accepts only
  `jdbc:postgresql:`). The compat `Driver.acceptsURL` should accept exactly
  pgjdbc's set. Forms:
  - `jdbc:postgresql:database`
  - `jdbc:postgresql:/` and `jdbc:postgresql:` (all defaults)
  - `jdbc:postgresql://host/database`
  - `jdbc:postgresql://host:port/database`
  - `jdbc:postgresql://host1:port1,host2:port2/database` (multi-host)
  - `jdbc:postgresql:///database?service=...` (service file)
  - query string params after `?`, `&`-separated, percent-encoded
  (unit)
- [x] **W-B2** Query-string param-name translation already exists; extend it to
  run every name through the W-A1 classification table (warn/drop/translate) and
  to **value-translate** enum params in the URL exactly as in `Properties`. Unify
  `translateUrl` and `translateProperties` onto one translator so URL and
  Properties paths cannot diverge. (unit)
- [x] **W-B3** Precedence and merge: pgjdbc merges URL params over `Properties`
  defaults; verify our merge order matches and that `user`/`password` from
  `Properties` win where pgjdbc says they do. (unit)
- [ ] **W-B4** `service=` / `PGSERVICE` and `PGSERVICEFILE` resolution: core
  already does `pg_service.conf` (C5.3); ensure the compat path triggers it and
  that pgjdbc's `?service=` URL form reaches it. (unit + it) *(2026-07-28: not landed)*
- [x] **W-B5** Multi-host + `targetServerType`/`loadBalanceHosts` URL parsing
  routes to core multi-host (C20.1). Verify pgjdbc `targetServerType` value
  spellings (`primary|secondary|preferSecondary|any`...) translate to core's
  set. (it)

---

## Workstream C -- Public vendor API (`org.postgresql.*`)

This is the largest ring. Each item creates an `org.postgresql.*`-packaged type
that wraps/extends our `org.postgresql.client.*` implementation. Where pgjdbc's type
is an interface our connection must *return* (e.g. `conn.unwrap(PGConnection.class)`),
our JDBC objects must implement or be adaptable to it.

### C1 -- PGProperty `(SHIM, high priority)`

- [x] **W-C1** Implement `org.postgresql.PGProperty` as an enum mirroring
  pgjdbc's: each constant with name, default, description, and (in pgjdbc)
  `getSetString`, `get(Properties)`, `set(Properties,...)`, `isPresent`,
  `getName`, `getDefaultValue`, `getChoices`. Many apps and the test suite
  reference `PGProperty.USER`, `PGProperty.PREPARE_THRESHOLD`, etc. directly.
  Back each constant by the W-A1 table so `PGProperty` and the translator share
  one source of truth. (unit)
- [x] **W-C2** CI/test check: every `PGProperty` constant has a classification
  entry (no orphan properties); drives W-A6 matrix. (unit) *(2026-07-28: partial -- tests exist; the W-A6 matrix half missing)*

### C2 -- PGConnection `(SHIM, high priority)`

- [x] **W-C3** Define `org.postgresql.PGConnection` (interface, signature-compatible
  with pgjdbc) and make `org.postgresql.client.jdbc.PgConnection`'s
  `unwrap(PGConnection.class)` return an adapter implementing it. Methods to
  cover, in priority order:
  - `getBackendPID()` -> core backend PID (CORE expose if not public).
  - `setPrepareThreshold/getPrepareThreshold`,
    `setDefaultFetchSize/getDefaultFetchSize` -> jdbc/core knobs.
  - `getParameterStatuses()` / `getParameterStatus(String)` -> core
    ParameterStatus map.
  - `getPreferQueryMode()`, `getAutosave()/setAutosave()`.
  - `getTransactionState()`.
  - `createArrayOf(String, Object)` (already via JDBC).
  - `addDataType(String, Class<? extends PGobject>)` /
    `addDataType(String, String)` -> register custom codec mapping a PG type name
    to a `PGobject` subclass (depends on W-D PGobject + core user-codec C10.11).
  - `getNotifications()` / `getNotifications(int timeout)` -> notifications
    (depends on W-F1).
  - `getCopyAPI()` -> `CopyManager` (W-F2).
  - `getLargeObjectAPI()` -> `LargeObjectManager` (W-F3).
  - `getReplicationAPI()` -> replication (W-F4, may stay UNSUPPORTED initially).
  - `cancelQuery()` -> core cancellation (C14.1).
  - `getAdaptiveFetchSize...` (optional).
  (unit + it). **(epic)** *(2026-07-28: partial -- addDataType throws, no getReplicationAPI(), setAutosave change throws, adaptive fetch throws)*

### C3 -- PGStatement / PGResultSetMetaData / PGNotification `(SHIM)`

- [x] **W-C4** `org.postgresql.PGStatement` interface + adapter from `PgStatement`:
  `getLastOID()` (INSERT oid from CommandComplete), `setPrepareThreshold/get`,
  `isUseServerPrepare/setUseServerPrepare`, `setUseServerPrepare`, the
  long-`maxRows` accessors. (unit + it) *(2026-07-28: partial -- getLastOID() hardcoded 0, long-maxRows accessors absent)*
- [x] **W-C5** `org.postgresql.PGResultSetMetaData` interface + adapter from
  `PgResultSetMetaData`: `getBaseColumnName`, `getBaseTableName`,
  `getBaseSchemaName`, `getFormat`. Needs the column base-table resolution we
  already do for updatable result sets (C23.16). (unit + it)
- [x] **W-C6** `org.postgresql.PGNotification` interface (name, PID, parameter)
  returned by `PGConnection.getNotifications()` (pairs with W-F1). (unit + it)

### C4 -- Driver version identity `(SHIM)`

- [x] **W-C7** `org.postgresql.Driver` static helpers some code calls:
  `getVersion()`, `isRegistered()`, `register()`/`deregister()`,
  `getDefaultProperties()`, `parseURL(String, Properties)` (returns a parsed
  `Properties`, used by tests). Decide reported version (section 3.4). (unit) *(2026-07-28: partial -- getVersion() and getDefaultProperties() absent)*

---

## Workstream D -- Exceptions, SQLState, and data-type objects

### D1 -- Exceptions `(SHIM, high priority)`

- [x] **W-D1** `org.postgresql.util.PSQLState` enum (the full set of constants the
  test suite and apps reference: `UNIQUE_VIOLATION`, `CONNECTION_FAILURE`,
  `INVALID_AUTHORIZATION_SPECIFICATION`, ...). Back by SQLSTATE strings. (unit)
- [x] **W-D2** `org.postgresql.util.PSQLException` extending `SQLException`, with
  `getServerErrorMessage()` returning `org.postgresql.util.ServerErrorMessage`,
  plus `ServerErrorMessage` exposing all PG error fields (severity, SQLSTATE,
  message, detail, hint, position, where, schema, table, column, constraint,
  file, line, routine). Map our core `PgException` fields onto it. (unit + it)
- [x] **W-D3** Make the JDBC layer throw (or be adaptable to) `PSQLException` for
  compat consumers: either (a) the compat connection wraps results to rethrow as
  `PSQLException`, or (b) `PgSqlExceptions` in jdbc grows a pluggable factory the
  compat module installs. **Decision needed** (W-I). Many catch blocks do
  `catch (PSQLException e)` or `instanceof`. (unit + it)

### D2 -- PGobject and the type zoo `(SHIM)`

- [x] **W-D4** `org.postgresql.util.PGobject` base class (the extension point for
  custom/unknown types; `setType/getType/setValue/getValue`, `Serializable`,
  `Cloneable`). Wire `getObject`/`setObject` in the compat path so unknown types
  round-trip as `PGobject` like pgjdbc, and `addDataType` (W-C3) can register
  subclasses. Depends on core user-codec extension (C10.11). (unit + it) *(2026-07-28: partial -- addDataType registration still throws)*
- [x] **W-D5** `org.postgresql.geometric.*`: `PGpoint`, `PGbox`, `PGcircle`,
  `PGline`, `PGlseg`, `PGpath`, `PGpolygon` (all `PGobject` subclasses with
  text parse/format). Add core codecs if missing (CORE) or parse in the PGobject
  text layer. (unit + it)
- [x] **W-D6** `org.postgresql.util.PGInterval` (`PGobject` subclass with
  years/months/days/hours/minutes/seconds; interop with our interval codec) and
  `PGmoney` (money type). (unit + it)
- [x] **W-D7** `org.postgresql.util.HStoreConverter` + hstore as `Map` (pgjdbc
  supports hstore when the extension is installed). Lower priority. (unit + it)

---

## Workstream E -- DataSources, XA, pooling (`org.postgresql.ds` / `org.postgresql.xa`)

Code and the test suite import these concrete classes by name. We have
equivalents under `org.postgresql.client.jdbc.Pg*`; create pgjdbc-named subclasses or
thin wrappers.

- [x] **W-E1** `org.postgresql.ds.PGSimpleDataSource` extending/wrapping
  `PgSimpleDataSource`, with pgjdbc's bean setters (`setServerName(s)`,
  `setPortNumber(s)`, `setDatabaseName`, `setUser`, `setPassword`,
  `setApplicationName`, `setSsl`, `setSslmode`, ... and the `setProperty` /
  `getProperty(PGProperty)` accessors from `BaseDataSource`). pgjdbc exposes a
  bean property per connection property; back them by the W-A1 table. **(epic)**
  (unit + it)
- [x] **W-E2** `org.postgresql.ds.PGConnectionPoolDataSource` wrapping
  `PgConnectionPoolDataSource`. (unit + it)
- [x] **W-E3** `org.postgresql.xa.PGXADataSource` wrapping `PgXADataSource`;
  `org.postgresql.xa.PGXAConnection` if referenced. (unit + it) *(2026-07-28: partial -- no org.postgresql.xa.PGXAConnection class)*
- [x] **W-E4** `org.postgresql.ds.common.BaseDataSource` shape (abstract bean base
  the above share and that some app code references for `getUrl()`/`setUrl()`,
  `getProperty`/`setProperty(PGProperty, String)`). (unit)
- [ ] **W-E5** Deprecated `org.postgresql.ds.PGPoolingDataSource`: provide a
  minimal working shim (it is deprecated upstream; back it by our simple
  datasource without a real internal pool, documented). (unit) *(2026-07-28: not landed)*

---

## Workstream F -- Extension APIs

### F1 -- Notifications `(SHIM + maps to C18.1)`

- [x] **W-F1** `PGConnection.getNotifications()` / `getNotifications(int)` backed
  by core LISTEN/NOTIFY (C18.1). Return `org.postgresql.PGNotification[]`
  (W-C6). Map core polling/blocking-with-timeout to pgjdbc semantics (returns
  null/empty when none; the int overload blocks up to the timeout). (unit + it)

### F2 -- COPY `(SHIM + maps to C17)`

- [x] **W-F2** `org.postgresql.copy.CopyManager` (`copyIn(String, InputStream)`,
  `copyIn(String, Reader)`, `copyOut(String, OutputStream/Writer)`, and the
  `CopyIn`/`CopyOut` interfaces) over core COPY (C17.1/C17.2). Plus
  `PGCopyInputStream`/`PGCopyOutputStream`. Reachable via
  `PGConnection.getCopyAPI()`. (unit + it)

### F3 -- Large objects `(SHIM + maps to C19.1)`

- [x] **W-F3** `org.postgresql.largeobject.LargeObjectManager` and `LargeObject`
  over core `lo_*` fastpath (C19.1). Reachable via
  `PGConnection.getLargeObjectAPI()`. pgjdbc's `Blob`/`Clob` are large-object
  backed; ensure our `PgBlob`/`PgClob` interop. (unit + it)

### F4 -- Replication / Fastpath `(CORE-dependent / OOS)`

- [ ] **W-F4** `org.postgresql.replication.*` (`PGReplicationConnection`, stream
  builders) -- depends on core replication (C21, not yet built). Until then:
  `getReplicationAPI()` throws a clear unsupported error. (it) *(2026-07-28: not landed)*
- [ ] **W-F5** `org.postgresql.fastpath.Fastpath` -- deprecated upstream; provide
  only if the test suite needs it, else document as unsupported. (unit) *(2026-07-28: unverified)*

---

## Workstream G -- Behavioral parity (the subtle ring)

Things that are not types but behaviors the suite/apps depend on.

- [x] **W-G1** Result-set column-label case and `findColumn` semantics match
  pgjdbc (interacts with `disableColumnSanitiser`). *(2026-07-28: partial -- disableColumnSanitiser interaction unimplemented)*
- [x] **W-G2** `DatabaseMetaData.getDriverName()`/`getDriverVersion()` and
  `getDatabaseProductName` return pgjdbc-shaped strings where frameworks parse
  them (Hibernate/Flyway dialect detection). (unit)
- [x] **W-G3** Generated-keys behavior parity (pgjdbc's `RETURNING` rewrite and
  `getGeneratedKeys()` column set). (it) *(2026-07-28: partial -- deliberate divergence recorded (index-based keys supported where pgjdbc throws 0A000))*
- [x] **W-G4** Batch semantics + `BatchUpdateException` update counts match
  pgjdbc, including `reWriteBatchedInserts` when W-A3 lands. (it) *(2026-07-28: partial -- intentional update-count divergence (ADR-0016); batch cluster remains in KNOWN-FAILURES)*
- [x] **W-G5** `escapeSyntaxCallMode` + `{call}`/`{? = call}` handling parity for
  `CallableStatement`. (it) *(2026-07-28: partial -- Jdbc3CallableStatementTest cluster remains)*
- [x] **W-G6** Type mapping parity sweep: `getObject` default Java types per OID
  match pgjdbc (e.g. `timestamptz` -> what class, `numeric`, arrays, `uuid`,
  `json`). Document deliberate divergences. (it)
- [x] **W-G7** `setObject` with `PGobject` and with `Types.OTHER` parity. (it)

---

## Workstream H -- Running the pgjdbc test suite

- [x] **W-H1** Stand up a `postgresql-client-pgjdbc-tck` (or test-only sourceset in the
  compat module) that pulls the upstream pgjdbc **test sources** (a pinned
  version, e.g. REL42.x) but **not** the pgjdbc main jar; compile them against
  our compat jar. Document the version pin and license. (no tests itself; it is
  the harness) **(epic)** *(landed as compat-suites/pgjdbc, not a tck module)*
- [x] **W-H2** Provide the test-suite's expected fixtures/config
  (`build.properties`-equivalent: host, port, db, user) via Testcontainers
  (reuse C0.10 harness). (it) *(landed via pgjdbc's compose stack, not Testcontainers)*
- [x] **W-H3** First run: collect compile failures (missing `org.postgresql.*`
  types) -> these drive the priority of Workstreams C-F. Iterate until the suite
  *compiles*. (no tests)
- [x] **W-H4** First green pass on a core subset (connection, statement,
  prepared statement, resultset, metadata basics). (it)
- [x] **W-H5** Triage matrix (mirrors C23.15): classify every pgjdbc test class as
  pass / pass-with-limitation / deliberately-divergent / unsupported / N-A, with
  a one-line reason each. Checked in as `docs/pgjdbc-tck-matrix.md`. (no tests) *(2026-07-28: partial -- KNOWN-FAILURES + EXCLUDED-CLASSES exist; no per-class triage matrix doc)*
- [ ] **W-H6** Wire the suite into a dedicated CI profile (opt-in, like the
  integration profile) so regressions are caught. (no tests) *(2026-07-28: not landed)*

---

## Workstream I -- Decisions to lock before building (open questions)

- [x] **W-I1** Exception strategy (W-D3): does the JDBC layer natively throw
  `PSQLException`, or does the compat layer re-wrap? Re-wrapping is cleaner
  layering but risks losing identity on exceptions thrown deep in core. Lean:
  pluggable exception factory in `postgresql-client-jdbc` that the compat module installs.
- [x] **W-I2** Reported driver version (section 3.4): emulate a pgjdbc 42.x
  version string for framework autodetection, or report pg-java's own and fix
  frameworks via dialect config? Lean: emulate, with an override property. *(2026-07-28: partial -- resolved against 42.x emulation; only the driver name is pgjdbc-shaped, no override property)*
- [x] **W-I3** Strict vs lenient unknown-property mode (3.3): default lenient
  (warn+drop) with an opt-in `pgjavaStrictCompat=true` that errors. Confirm. *(2026-07-28: partial -- lenient default shipped; no strict opt-in exists)*
- [x] **W-I4** Do we re-expose `org.postgresql.jdbc.PreferQueryMode`,
  `AutoSave`, `SslMode` enums (pgjdbc places these in `org.postgresql.jdbc`)?
  Some code imports them. Lean: yes, thin enums delegating to core.
- [ ] **W-I5** Scope cut for first "drop-in beta": which workstreams are required
  for a credible drop-in claim vs deferred. Proposed MVP cut below. *(2026-07-28: unverified)*

---

## Suggested phasing / MVP cut for a "drop-in beta"

Ruthless minimum to claim drop-in for the **common** application (Spring/Hibernate
/Flyway + plain JDBC), deferring the long tail:

1. W-A0, W-A1 (parser keys + classification/warn policy).
2. Tier-0 verify + Tier-1 properties (W-A2) and B1-B3 (URLs).
3. W-C1 `PGProperty`, W-C3 `PGConnection` (PID, parameter statuses, prepare
   threshold, fetch size, cancel), W-C7 `Driver` statics + version.
4. W-D1/D2/D3 `PSQLState`/`PSQLException`/`ServerErrorMessage` + exception wiring.
5. W-D4 `PGobject` (unknown-type round-trip).
6. W-E1 `org.postgresql.ds.PGSimpleDataSource` with bean setters.
7. W-G2 driver/database product name strings (framework autodetect).
8. W-H1..H4 compile + first green subset of the pgjdbc suite.

Deferred past beta: geometric/`PGInterval`/`PGmoney`/hstore (W-D5..D7), COPY/LO
extension APIs (W-F2/F3) unless an app needs them, replication/fastpath
(W-F4/F5), XA/CPDS pgjdbc-named wrappers (W-E2/E3) beyond what the suite forces,
adaptive fetch and binary-transfer lists (Tier-2/3 tail), the full TCK green
(W-H5/H6).

## Out of scope (mirrors overall.md, ADR-0004)

- GSSAPI/Kerberos/SSPI/OAUTHBEARER auth and GSS transport (`gsslib`,
  `jaasApplicationName`, `kerberosServerName`, `useSpnego`, `gssEncMode=require`):
  clear unsupported-mechanism error, never silent.
- A real built-in pool inside `PGPoolingDataSource` (deprecated upstream).
- Bug-for-bug replication of pgjdbc behaviors we deliberately diverge on (e.g.
  `ssl=true` meaning, ADR-0009); every such divergence is documented in the
  property matrix and TCK triage.

## References

- pgjdbc `PGProperty` enum (authoritative connection-property list).
- pgjdbc public packages: `org.postgresql` (`PGConnection`, `PGStatement`,
  `PGNotification`, `PGResultSetMetaData`, `Driver`), `org.postgresql.ds`,
  `org.postgresql.xa`, `org.postgresql.util` (`PSQLException`, `PSQLState`,
  `PGobject`, `ServerErrorMessage`, `PGInterval`), `org.postgresql.geometric`,
  `org.postgresql.largeobject`, `org.postgresql.copy`, `org.postgresql.replication`.
- Our stack: `org.postgresql.client.jdbc.*` (PgDriver, PgConnection, ...),
  `org.postgresql.client.core.PgConnectionConfig` + `ConnectionStringParser`.
- [overall.md](overall.md) phases C17 (COPY), C18 (LISTEN/NOTIFY), C19 (LO),
  C20 (multi-host), C21 (replication), C23 (JDBC layer).
