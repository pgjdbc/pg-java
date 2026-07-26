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

ADR-0020 classifies these Internal, but they are still in unqualified `exports` packages: JPMS is
supposed to be the enforcement, and until they move, the only thing standing between them and a
downstream consumer is this sentence. The manifest test tracks them as a distinct set so the list can
only shrink -- adding a new name to it needs a deliberate edit and a reviewer asking why.

The ten types nothing outside core referenced have already moved to the non-exported
`org.postgresql.client.core.internal` (with `SqlStates`, `TlsChannelBinding` and
`ProtocolVersionUnsupportedException`, which the move pulled along). `ConnectionStringParser` and
`PgBooleans` followed into `org.postgresql.client.core.internal.jdbc`, qualified-exported to the
JDBC module alone -- "friend, not public", which is what ADR-0020 section 2 asks a qualified export
to express.

The three that remain all reach package-private core internals (`CoreConnection` through fourteen of
them, `CorePreparedStatement` through `SimpleRowMetadata`, `BufferedResultStream` through
`SimpleRow`), so they cannot move one at a time: the execution engine moves as a unit or not at all.
That is a single coherent piece of work, tracked in `docs/follow-up.md`.

| type | why it is still exported |
| --- | --- |
| `CoreConnection` | `PgConnection` is now the full native interface and both adapters bind it, so no qualified export is needed; what remains is moving the class, which means making its many package-private collaborators' entry points visible across the package split. |
| `CorePreparedStatement` | The `PgPreparedStatement` interface now exists and jdbc binds it; the class is free to move. |
| `BufferedResultStream` | Consumers should bind `ScrollableResultStream`; jdbc still names the class. |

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

`AuthMethod`, `Autosave`, `ChannelBindingMode`, `IsolationLevel`, `ProtocolVersionPolicy`,
`QueryMode`, `SslMode`, `SslNegotiation`, `StringType`, `TargetServerType`.

### Exceptions (ADR-0007)

`PgException`, `PgAuthenticationException`, `PgBatchException`, `PgConfigurationException`,
`PgConnectionException`, `PgDataException`, `PgInsufficientResourcesException`,
`PgIntegrityConstraintException`, `PgServerException`, `PgSyntaxException`, `PgTimeoutException`,
`PgTlsException`, `PgTransactionRollbackException`, `PgExceptions`.

### Pipelining, COPY, large objects

`PgPipeline`, `PgPipelineBatch`, `PgPipelineStatement`, `PgCopyInStream`, `PgCopyOutStream`,
`PgLargeObject`.

ADR-0020 section 6 requires these to be **interfaces** with the implementation Internal, since a consumer
calls behavior on them and a concrete class leaks every public member it will ever have. They ship
concrete today; extracting the interfaces is outstanding work, tracked in `docs/follow-up.md`. They
are listed Stable because the *contract* is committed -- the class-versus-interface shape is the part
still moving.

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
