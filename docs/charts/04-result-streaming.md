# Result streaming and the pull-first model

How result sets are represented: the stream hierarchy, the lifecycle of a
stream on the single shared socket, and the transient-row / zero-copy model.
Source: `PgResultStream.java`, `PullResultStream.java`, `SimpleRow.java`,
`DataRow.java`. Related ADRs: ADR-0005 (pull-first streaming), ADR-0008
(buffer and memory management).

## Stream type hierarchy

```mermaid
classDiagram
    class PgResultStream {
        <<interface>>
        +metadata() RowMetadata
        +next() boolean
        +currentRow() Row
        +summary() ResultSummary
        +close()
    }
    class ScrollableResultStream {
        <<interface>>
        +absolute(row) / relative(n) / first() / last()
    }
    class PullResultStream {
        <<abstract>>
        reads the live wire, one row per next()
        #prime() template method -- read to first row
        drains to ReadyForQuery on complete/close
    }
    class SimpleQueryResultStream {
        primes on RowDescription
    }
    class ExtendedQueryResultStream {
        primes on ParseComplete + BindComplete;
        handles PortalSuspended fetch batches
    }
    class BufferedResultStream {
        fully materialized rows;
        used for JDBC scrollable/updatable
    }
    class PipelineResultStream {
        rows pre-drained by pipeline read-ahead;
        must NOT drain to ReadyForQuery mid-pipeline
    }

    PgResultStream <|-- ScrollableResultStream
    PgResultStream <|.. PullResultStream
    PullResultStream <|-- SimpleQueryResultStream
    PullResultStream <|-- ExtendedQueryResultStream
    ScrollableResultStream <|.. BufferedResultStream
    PgResultStream <|.. PipelineResultStream
```

Only one intentional exception to "never buffer": a JDBC
scrollable/updatable statement drains the live stream into a
`BufferedResultStream`, because JDBC scroll semantics demand random access.

## Lifecycle: the connection-busy contract

One socket, one open stream at a time. `busy` is set when the query is sent
and cleared only when the stream drains to `ReadyForQuery` -- this is what
makes pull-first safe without a background reader thread:

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Priming: execute() -- send, busy=true
    Priming --> Streaming: RowDescription read
    Priming --> Draining: CommandComplete / EmptyQueryResponse<br/>(no result set)
    Priming --> Failed: ErrorResponse
    Streaming --> Streaming: next() -> DataRow<br/>(re-point transient SimpleRow)
    Streaming --> Suspended: PortalSuspended<br/>(fetchSize batch exhausted)
    Suspended --> Streaming: send Execute(fetchSize) + Flush
    Streaming --> Draining: CommandComplete
    Streaming --> Failed: ErrorResponse
    Streaming --> Draining: close() early --<br/>discard remaining rows / close portal
    Failed --> Draining: drain discarded messages
    Draining --> Idle: ReadyForQuery -><br/>onQueryComplete(txnStatus), busy=false
    Idle --> [*]
```

Early `close()` and full consumption converge on the same end state; draining
is idempotent.

## The transient row: zero copies from socket to getInt()

```mermaid
flowchart LR
    subgraph socket["WireChannel read path"]
        buf["Shared accumulation buffer<br/><i>bytes from transport.read()</i>"]
        frame["Frame -- zero-copy view<br/>(offset + length into buf)"]
    end

    subgraph decoded["Decoded message"]
        dr["DataRow(payload, offsets[], lengths[])<br/><i>per-column offset/length;<br/>length -1 = SQL NULL;<br/>nothing materialized</i>"]
    end

    subgraph rowapi["Row API"]
        sr["SimpleRow -- ONE reused instance;<br/>update(dataRow) just re-points it"]
        get1["getInt / getLong (text col):<br/>parse ASCII digits in place<br/>via AsciiNumbers -- no String"]
        get2["getString: decode UTF-8<br/>at offset/length"]
        get3["getObject / binary col:<br/>CodecRegistry: type OID -> Codec<br/>codec.decode(slice, format, ctx)"]
    end

    buf --> frame --> dr --> sr
    sr --> get1
    sr --> get2
    sr --> get3
```

Two rules fall out of this:

- **The `Row` is valid only until the next `next()`** -- the underlying buffer
  gets reused. Retaining data requires an explicit copy (the pipeline's
  read-ahead does exactly that via `DataRow.detach()`).
- **A `DataRow` doesn't know text vs binary.** The format code lives in the
  `RowDescription`'s per-field metadata, which is why every stream primes by
  reading the `RowDescription` before returning to the caller.
