# Module and package relationships

Charts of how the Maven modules relate to each other, and how the packages
inside `postgresql-client` fit together. See `README.md` (project layout) and
ADR-0002 (module boundaries and dependency policy) for the prose version.

## Module dependency graph

Dependencies flow strictly one way: `pgjdbc-compat -> jdbc -> core -> protocol`.
The protocol module depends on nothing; nothing below it knows about sockets.

```mermaid
flowchart TD
    subgraph published["Published artifacts (eventually)"]
        compat["postgresql-client-pgjdbc-compat<br/><i>org.postgresql.* source-compat shim</i>"]
        jdbc["postgresql-client-jdbc<br/><i>java.sql.* driver on top of core</i>"]
        core["postgresql-client<br/><i>native PostgreSQL-first driver:<br/>connections, auth, TLS, query protocols</i>"]
        protocol["postgresql-client-protocol<br/><i>sans-I/O wire codec:<br/>messages in, bytes out -- no sockets</i>"]
    end

    subgraph buildonly["Build-only (never published)"]
        bench["postgresql-client-bench<br/><i>driver-agnostic JDBC benchmark;<br/>driver under test supplied at runtime</i>"]
        benchjmh["postgresql-client-bench-jmh<br/><i>server-free JMH micro-benchmarks;<br/>the bytes/op KPI</i>"]
        coverage["postgresql-client-coverage<br/><i>aggregated JaCoCo report</i>"]
        smoke["postgresql-client-native-smoke<br/><i>GraalVM native-image metadata gate</i>"]
    end

    compat --> jdbc
    jdbc --> core
    core --> protocol

    smoke -. "compiles metadata from" .-> jdbc
    smoke -. "compiles metadata from" .-> compat
    coverage -. "aggregates coverage of" .-> published
    bench -. "loads pg-java or pgjdbc<br/>at runtime, bundles neither" .-> jdbc
    benchjmh -. "benchmarks" .-> core
```

## What each layer adds

Each layer only speaks to the one directly beneath it. The same query API
"surface" gets re-expressed at each level:

```mermaid
flowchart LR
    app["Application"]

    subgraph L4["pgjdbc-compat"]
        d1["org.postgresql.Driver<br/>PGConnection, PGobject, CopyManager..."]
    end
    subgraph L3["jdbc"]
        d2["PgDriver / PgConnection<br/>PgStatement, PgResultSet,<br/>DataSource, XA"]
    end
    subgraph L2["core"]
        d3["PgConnections / PgConnection<br/>PgResultStream, PgPipeline,<br/>Row, codecs"]
    end
    subgraph L1["protocol"]
        d4["FrontendMessage / BackendMessage records<br/>FrameWriter / FrameReader<br/>ProtocolEncoder / ProtocolDecoder"]
    end

    server[("PostgreSQL")]

    app -- "legacy pgjdbc imports" --> d1
    app -- "plain JDBC" --> d2
    app -- "native API" --> d3
    d1 -- "JDK dynamic Proxy,<br/>vendor methods only" --> d2
    d2 -- "SQL rewrite, JDBC semantics" --> d3
    d3 -- "typed message records" --> d4
    d4 -- "bytes via Transport" --> server
```

Key point: the compat shim is *almost a no-op* -- `createStatement`,
`prepareStatement`, and everything else on `java.sql.Connection` pass straight
through the proxy to the native JDBC connection. Only pgjdbc vendor methods
(`getBackendPID`, `getNotifications`, ...) are intercepted.

## Inside postgresql-client

The core module's main collaborators, grouped by concern:

```mermaid
flowchart TD
    subgraph api["Public API"]
        CC["PgConnection<br/><i>impl: package-private CoreConnection</i>"]
        PS["PgPreparedStatement<br/><i>impl: package-private CorePreparedStatement</i>"]
        PP["PgPipeline / PgPipelineStatement"]
        RS["PgResultStream / Row / RowMetadata"]
    end

    subgraph exec["Execution internals"]
        PE["PipelinedExchange<br/><i>windowed write + drain engine</i>"]
        PRS["PullResultStream<br/>Simple / Extended subclasses"]
        PiRS["PipelineResultStream"]
        PSC["PreparedStatementCache<br/><i>LRU, promote to named after threshold</i>"]
        PEnc["ParameterEncoder"]
        CR["codec/*<br/><i>CodecRegistry: OID -> Codec</i>"]
    end

    subgraph conn["Connection establishment"]
        PCs["PgConnections<br/><i>multi-host connect loop</i>"]
        SO["StartupOrchestrator"]
        AU["auth/*<br/><i>SCRAM, MD5, cleartext</i>"]
        TN["TlsNegotiator / TlsContexts"]
        SB["SessionBootstrap"]
    end

    subgraph wire["Wire I/O"]
        WC["WireChannel<br/><i>owns encoder, decoder, read buffer</i>"]
        TR["transport/*<br/>SocketTransport | TlsTransport | UnixSocketTransport"]
    end

    proto["postgresql-client-protocol<br/><i>message records + framing</i>"]

    CC --> PRS
    CC --> PP --> PE
    CC -- "executeBatch" --> PE
    CC --> PSC
    CC --> PEnc --> CR
    PRS --> RS
    PiRS --> RS
    PP --> PiRS
    PCs --> SO --> AU
    PCs --> TN
    PCs --> SB
    SO --> WC
    CC --> WC
    PE --> WC
    PRS --> WC
    WC --> TR
    WC --> proto
```
