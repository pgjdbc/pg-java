# Life of a query

Chart companion to [docs/life-of-a-query.md](../life-of-a-query.md), which
traces the same path in prose with code excerpts. Related ADRs: ADR-0001 (I/O
and concurrency), ADR-0005 (pull-first streaming), ADR-0012 (prepared
statement and query-mode policy).

## The layers a query passes through

```mermaid
flowchart TD
    app["Application:<br/>stmt.executeQuery(sql)"] --> shim["org.postgresql proxy<br/><i>pass-through for java.sql methods</i>"]
    shim --> pgstmt["PgStatement (jdbc)<br/>rewrite(sql): strip JDBC {escape} syntax<br/>apply query timeout"]
    pgstmt --> corecall{"Bind<br/>parameters?"}
    corecall -- "no -- plain Statement" --> simple["CoreConnection.execute(sql)<br/><b>simple protocol</b> -- one Query('Q') message"]
    corecall -- "yes -- PreparedStatement" --> extended["CoreConnection.execute(sql, params)<br/><b>extended protocol</b> -- Parse/Bind/<br/>Describe/Execute/Sync in one flush"]
    simple --> stream["PgResultStream<br/><i>returned immediately after the send,<br/>before any rows are read</i>"]
    extended --> stream
    stream --> consume{"metadata()<br/>.columnCount() > 0?"}
    consume -- yes --> rs["new PgResultSet(stmt, stream)<br/><i>wraps the LIVE stream -- no buffering</i>"]
    consume -- no --> count["Update count from<br/>stream summary"]
    rs --> next["rs.next() -> stream.next()<br/>decode exactly one DataRow<br/>off the wire per call"]
```

## Simple protocol: the wire sequence

```mermaid
sequenceDiagram
    participant J as PgStatement (jdbc)
    participant C as CoreConnection
    participant W as WireChannel
    participant S as PostgreSQL

    J->>C: execute("SELECT id, name FROM users")
    C->>C: requireIdle() -- connection-busy contract
    C->>C: ensureTransactionOpen(), arm query timeout
    C->>W: send(Query(sql))
    W->>S: 'Q' + length + sql + NUL
    C->>C: busy = true
    C-->>J: SimpleQueryResultStream (the pull cursor)

    Note over J,S: prime() runs in the stream constructor,<br/>so metadata is ready before the caller sees the stream
    S-->>W: RowDescription ('T')
    W-->>C: metadata built

    loop each rs.next()
        S-->>W: DataRow ('D')
        W-->>J: transient SimpleRow re-pointed<br/>at the new DataRow (zero-copy view)
    end

    S-->>W: CommandComplete ('C')
    S-->>W: ReadyForQuery ('Z' + txn status)
    C->>C: onQueryComplete(status) -- busy = false
    Note over C: connection idle, reusable
```

## Extended protocol: one flush, then pull

```mermaid
sequenceDiagram
    participant J as PgPreparedStatement
    participant C as CoreConnection
    participant S as PostgreSQL

    J->>C: execute(sql, params [, fetchSize])
    C->>C: ParameterEncoder: params -><br/>type OIDs + wire bytes
    alt fetchSize == 0 (default)
        C->>S: Parse, Bind, Describe(portal),<br/>Execute(unlimited), Sync -- ONE flush
    else fetchSize > 0
        C->>S: Parse, Bind, Describe(portal),<br/>Execute(fetchSize), Flush -- Sync deferred
    end
    C-->>J: ExtendedQueryResultStream

    S-->>C: ParseComplete, BindComplete
    S-->>C: RowDescription (or NoData)

    loop rows
        S-->>C: DataRow*
        alt portal exhausted for this batch
            S-->>C: PortalSuspended
            C->>S: Execute(fetchSize), Flush -- next batch
        end
    end
    S-->>C: CommandComplete
    C->>S: Sync (if it was deferred)
    S-->>C: ReadyForQuery
```

## Which path runs? (query-mode + statement-cache policy)

`QueryMode` and the LRU `PreparedStatementCache` decide between the simple
protocol, an unnamed one-shot prepare, and a named server-side prepared
statement (ADR-0012):

```mermaid
flowchart TD
    exec["execute(sql, params)"] --> mode{"QueryMode?"}
    mode -- SIMPLE --> hasParams{"Server-side<br/>params?"}
    hasParams -- yes --> reject["Rejected -- simple protocol<br/>cannot bind parameters"]
    hasParams -- no --> simplePath["Simple protocol:<br/>Query(sql)"]
    mode -- "EXTENDED (default)" --> cache{"Executions of this SQL >=<br/>prepareThreshold?"}
    mode -- UNNAMED_ONLY --> unnamed
    cache -- no --> unnamed["Unnamed statement:<br/>Parse('') each time --<br/>pooler-safe, no server state"]
    cache -- yes --> named["Promote: Parse(S_n) once,<br/>then Bind/Execute reuse the<br/>named statement -- parse skipped"]
    named --> ddl{"Server error 0A000:<br/>'cached plan must not<br/>change result type'?"}
    ddl -- yes --> reprepare["Transparent re-prepare<br/>and retry once"]
    ddl -- no --> done["rows"]
    reprepare --> done
    unnamed --> done
    simplePath --> done
```

## The read loop: one place bytes come off the socket

Every read funnels through `WireChannel.next()`; the decoder frames
incrementally and dispatches on the type byte:

```mermaid
flowchart TD
    next["WireChannel.next()"] --> ask["decoder.next()"]
    ask --> have{"Complete frame<br/>buffered?"}
    have -- no --> read["transport.read(...)<br/><i>blocking; virtual-thread friendly --<br/>no lock held on the read path</i>"]
    read --> eof{"n < 0?"}
    eof -- yes --> dead["PgConnectionException:<br/>server closed the connection"]
    eof -- no --> feed["decoder.feed(bytes)<br/><i>FrameReader validates the length<br/>prefix against maxMessageLength<br/>BEFORE buffering (DoS guard)</i>"]
    feed --> ask
    have -- yes --> dispatch["switch on type byte:<br/>'T' RowDescription , 'D' DataRow ,<br/>'C' CommandComplete , 'Z' ReadyForQuery ,<br/>'E' ErrorResponse , ..."]
    dispatch --> zero["Frame is a zero-copy view into<br/>the shared accumulation buffer --<br/>no per-message copy"]
```

Async messages (`NoticeResponse`, `ParameterStatus`,
`NotificationResponse`) are intercepted inside the stream's `pull()` and
routed to the connection, so the row loop only ever sees row-relevant
messages.
