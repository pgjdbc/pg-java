# The core public API surface

The canonical, enumerated list of what `postgresql-client` supports, per ADR-0020. The ADR sets the
policy; this file holds the membership, because a list that changes every release does not belong in
an append-only record.

**A type is Stable only if it appears below as Stable. Absence means Internal**, whatever its
visibility says. `ApiSurfaceManifestTest` enforces exactly that: it reflects over the exported
packages and fails if a public type is missing here, if a type listed here has vanished, or if an
`@Experimental` annotation and this table disagree. The table is executable, not decorative.

## Tiers

| tier | promise | marker |
| --- | --- | --- |
| **Stable** | Backward compatible within a major version. Breaking it needs a major bump and a superseding entry here. | none |
| **Experimental** | Exported for use and feedback. May change or be removed in any release. | `@Experimental` |
| **Internal** | Not surface. May change at any time. Must not be referenced outside the core module except through a qualified export. | absent from this file |

## Pending relocation

**None.** Every type ADR-0020 classifies Internal is now unreachable from outside the module.

Two mechanisms got there, and the cheaper one did most of the work. Types nothing outside core
referenced moved to the non-exported `org.postgresql.client.core.internal`; `ConnectionStringParser`
and `PgBooleans` moved to `org.postgresql.client.core.internal.jdbc`, qualified-exported to the JDBC
module alone. The last three -- `CoreConnection`, `CorePreparedStatement` and `BufferedResultStream`
-- simply stopped being `public`. Their collaborators were already package-private, which is exactly
as unreachable as a non-exported package, so relocating them would have inflated thirty classes'
members to `public` to buy nothing a modifier did not already provide.

What made that possible was the interfaces: `PgConnection`, `PgPreparedStatement` and
`ScrollableResultStream.buffering` are what callers name, so the implementations had no reason to be
visible. `PgConnections.connect` returns `PgConnection` for the same reason -- a factory's return
type was the one thing forcing `CoreConnection` to be public.

Relocating the engine into `core.internal` remains available as tidying -- a flat package holding
both `PgInterval` and `PipelinedExchange` does not tell a newcomer which is which -- but it is an
organisational choice now, not a compatibility one, and it would be done against a package that is
already inert.

## Stable

### Connection and configuration

| type | supports |
| --- | --- |
| `PgConnection` | the connection contract |
| `PgConnections` | opening a connection |
| `PgConnectionConfig` | connection configuration (builder + accessors) |
| `PgConnectionListener` | connection lifecycle events |
| `SslConfig` | TLS material for a connection |
| `RequireAuth` | the `require_auth` policy |
| `Secret` | clearable credential material (ADR-0010) |
| `Capabilities` | server feature gating |
| `SessionState` | negotiated session settings |
| `ServerVersion` | server version comparison |
| `SizeLimits` | inbound size caps (ADR-0008) |
| `Oids` | built-in type OIDs |
| `HostAndPort` | a server address; appears in `PgConnectionConfig.hosts()` and the transport SPI |

### Result model

| type | supports |
| --- | --- |
| `PgResultStream` | the pull cursor (ADR-0005) |
| `PgPreparedStatement` | a named server-prepared statement (ADR-0012) |
| `ScrollableResultStream` | buffered, scrollable results |
| `Row` | transient row access |
| `RowMetadata` | result shape |
| `ColumnMetadata` | per-column metadata |
| `ResultSummary` | command tag / affected rows |
| `RowConsumer` | `forEach` |
| `RowMapper` | `map` |

### Value types

| type | supports |
| --- | --- |
| `PgComposite` | composite (row) values |
| `PgInterval` | `interval` |
| `PgRange` | range types |
| `PgMultirange` | multirange types (PG14+) |
| `PgNotification` | `LISTEN`/`NOTIFY` payloads |
| `PgNotice` | server notices |
| `PgServerMessage` | the full server error/notice fields (ADR-0007) |
| `TypedNull` | a NULL bound under a specific type OID |
| `TypedText` | a text value bound under a specific type OID |

### Configuration enums

`AuthMethod`, `Autosave`, `ChannelBindingMode`, `EscapeSyntaxCallMode`, `IsolationLevel`,
`ProtocolVersionPolicy`, `QueryMode`, `SslMode`, `SslNegotiation`, `StringType`,
`TargetServerType`.

### Exceptions (ADR-0007)

`PgException`, `PgAuthenticationException`, `PgBatchException`, `PgConfigurationException`,
`PgConnectionException`, `PgDataException`, `PgInsufficientResourcesException`,
`PgIntegrityConstraintException`, `PgServerException`, `PgSyntaxException`, `PgTimeoutException`,
`PgTlsException`, `PgTransactionRollbackException`, `PgExceptions`.

### Pipelining, COPY, large objects

`PgPipeline`, `PgPipelineBatch`, `PgPipelineStatement`, `PgCopyInStream`, `PgCopyOutStream`,
`PgLargeObject`.

All six are **interfaces**, as ADR-0020 section 6 requires: a consumer calls behavior on them, and a
concrete class would promise every public member it will ever have. Each implementation is
package-private in the same package and named for it:

| interface | implementation |
| --- | --- |
| `PgPipeline` | `CorePipeline` |
| `PgPipelineStatement` | `CorePipelineStatement` |
| `PgPipelineBatch` | `CorePipelineBatch` |
| `PgCopyInStream` | `CoreCopyInStream` |
| `PgCopyOutStream` | `CoreCopyOutStream` |
| `PgLargeObject` | `CoreLargeObject` |

Obtained from `PgConnection` (`pipeline()`, `copyIn`, `copyOut`, `openLargeObject`) and from
`PgPipeline` (`queue`, `queueBatch`); the driver supplies the only implementations, and none is
constructible from outside. This closes ADR-0020 section 6.

## Experimental

Marked `@Experimental`. Exported because the SPI is genuinely useful, not because it is settled.

### `org.postgresql.client.core.codec` -- the codec SPI (ADR-0011)

`Codec`, `CodecRegistry`, `Codecs`, `CodecContext`, `AbstractCodec`, `UserTypeCodecs`,
`CompositeText`.

### `org.postgresql.client.core.transport` -- the transport seam (ADR-0001)

`Transport`, `SocketTransport`, `TlsTransport`, `UnixSocketTransport`.

### `org.postgresql.client.core.auth` -- the authentication SPI

`Authenticator`, `AuthenticationProvider`, `AuthenticationContext`, `AuthExchange`,
`StandardAuthenticator`, `TrustAuthenticator`.

### In `org.postgresql.client.core`

| type | why not Stable |
| --- | --- |
| `Experimental` | the tier marker itself; its retention and target could still change |

## Changing this file

- **Adding** a Stable entry is a commitment. Prefer Experimental; promotion is cheap, demotion is not.
- **Removing or breaking** a Stable entry needs a major version bump and a note here saying what
  superseded it.
- A type that only the in-repo adapters need is not surface: give it a qualified export instead.
- Keep `@Experimental` and this table in agreement -- the manifest test fails otherwise.
