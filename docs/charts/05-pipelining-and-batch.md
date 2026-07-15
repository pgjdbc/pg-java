# Pipelining and batch execution

How `PgPipeline` (general pipelining) and `CoreConnection.executeBatch`
(one statement, many parameter sets) share one windowed engine, why the
window budgets differ, and how errors map to Sync sections. Source:
`PipelinedExchange.java`, `PgPipeline.java`, `PipelineHandle.java`,
`PipelineResultStream.java`. Related ADR: ADR-0019 (general pipelining API).

## One engine, two facades

```mermaid
flowchart TD
    subgraph facades["Public facades"]
        pipe["PgPipeline<br/><i>connection.pipeline()</i><br/>heterogeneous statements,<br/>row-returning allowed,<br/>explicit sync() boundaries"]
        batch["CoreConnection.executeBatch<br/><i>one SQL, many parameter sets</i><br/>row-free responses,<br/>chunk-atomic PgBatchException"]
    end

    engine["PipelinedExchange (package-private)<br/>window byte/count budgeting ,<br/>deferred Sync , drain-to-ReadyForQuery<br/>with first-error-wins"]

    wc["WireChannel<br/>beginSend / append / pendingBytes / flush"]

    jdbcPlain["JDBC plain Statement.executeBatch<br/><i>heterogeneous SQL -- one sync() per<br/>window, window-atomic failures</i>"]
    jdbcPrep["JDBC PreparedStatement.executeBatch"]

    jdbcPlain --> pipe
    jdbcPrep --> batch
    pipe --> engine
    batch --> engine
    engine --> wc

    pipe -. "window budget 64 KiB<br/>(responses stream rows --<br/>must fit kernel socket buffers)" .-> engine
    batch -. "window budget 8 MiB<br/>(responses are row-free:<br/>BindComplete/CommandComplete only)" .-> engine
```

Why N statements cost ~1 round trip instead of N: the server processes
messages in order without waiting for the client to read results; each `Sync`
answers with `ReadyForQuery`, and an error just discards messages until the
next `Sync`.

## The pipelining deadlock, and the window that prevents it

If the client writes blindly while the server streams rows back, both TCP
buffers can fill: server blocked writing rows, client blocked writing
messages, nobody reading. Flow control is a correctness concern here, not
tuning:

```mermaid
flowchart TD
    q["p.queue(sql, params)"] --> enc["Encode Parse('') / Bind / Describe /<br/>Execute(unlimited) into the outbound buffer<br/><i>(unnamed statement + portal -- server executes<br/>sequentially, so Parse('') never collides in flight)</i>"]
    enc --> encfail{"Encode<br/>failed?"}
    encfail -- yes --> trunc["Truncate outbound buffer back<br/>to the mark -- only this unit's<br/>bytes are rolled back"]
    encfail -- no --> full{"pendingBytes >=<br/>64 KiB window<br/>budget?"}
    full -- no --> q2(["return handle;<br/>caller queues more or reads"])
    full -- yes --> flushWin["Append Flush, flush the socket"]
    flushWin --> ra["READ-AHEAD: drain flushed units'<br/>responses into their handles --<br/>DataRow.detach() copies each buffered row<br/><i>(at most one window's responses<br/>ever un-drained)</i>"]
    ra --> q2

    style ra fill:#ffe9c9,stroke:#c77d00,color:#111
```

A single unit larger than the budget still makes progress: all outstanding
responses are drained before it is written.

## Sync sections and error semantics

`sync()` is the public error-boundary primitive. Each Sync closes a
*section*; in autocommit a section is one implicit transaction:

```mermaid
sequenceDiagram
    participant App as Application
    participant P as PgPipeline
    participant S as PostgreSQL

    App->>P: a = queue("insert ...", params)
    App->>P: b = queue("select ...")
    App->>P: sync()  -- section 1 boundary
    App->>P: c = queue("update ...")
    App->>P: sync()  -- section 2 boundary

    P->>S: Parse/Bind/Execute (a), Parse/Bind/Execute (b), Sync,<br/>Parse/Bind/Execute (c), Sync

    App->>P: a.results()
    S-->>P: responses for a
    Note over S: b fails: ErrorResponse -- server discards<br/>the rest of section 1 until the Sync
    App->>P: b.results()
    P-->>App: throws mapped PgServerException
    S-->>P: ReadyForQuery (section 1 rolled back)
    App->>P: c.results()
    S-->>P: responses for c -- section 2 unaffected
    P-->>App: c's rows/summary
```

Rules the handles enforce:

```mermaid
flowchart TD
    read["handle.results() / summary()"] --> fifo["Strict FIFO: reading handle k<br/>auto-completes earlier unread handles<br/>(drain-and-discard)"]
    fifo --> err{"This section hit<br/>an ErrorResponse?"}
    err -- "no" --> ok["Stream rows / summary"]
    err -- "yes, this handle failed" --> throwErr["Throw the mapped server error"]
    err -- "yes, an EARLIER handle<br/>in the section failed" --> skipped["Throw 'skipped' PgException<br/>carrying the section's first<br/>error as cause"]
    read --> nosync{"Error hit before<br/>any Sync sent?"}
    nosync -- yes --> recovery["Inject a recovery Sync<br/>so the drain can complete"]

    close["pipeline.close()"] --> tail["Discard the unflushed tail"]
    tail --> drainAll["Drain everything flushed<br/>to its ReadyForQuery"]
    drainAll --> release["Release connection exactly once --<br/>busy=false, last ReadyForQuery<br/>supplies the txn status"]
```

Caveat: sections are independent transactions only in autocommit. Inside an
explicit transaction the first error aborts it, and every later section fails
with `25P02` until rollback.

## Batch execution (`executeBatch`)

The batch facade pipelines one prepared statement with many parameter sets.
Responses are row-free, so windows can be much larger (8 MiB), and failures
are chunk-atomic:

```mermaid
flowchart TD
    start["executeBatch(sql, parameterSets)"] --> profile["Split parameter sets into runs by<br/>type profile -- a set whose inferred<br/>OIDs differ starts a new Parse/run"]
    profile --> cache["Named-statement reuse (N5.9):<br/>the prepared-statement cache can<br/>supply an already-parsed name,<br/>skipping Parse entirely"]
    cache --> win["Fill a window:<br/>Bind + Execute per parameter set<br/><i>(zero per-row allocation)</i>"]
    win --> fullw{"Window full?<br/>(count limit or<br/>8 MiB byte budget)"}
    fullw -- no --> win
    fullw -- yes --> syncw["Append Sync, flush socket"]
    syncw --> drain["Drain section to ReadyForQuery:<br/>collect a CommandComplete count<br/>per set; first error wins"]
    drain --> more{"More<br/>parameter sets?"}
    more -- yes --> win
    more -- no --> res{"Any window<br/>failed?"}
    res -- no --> counts(["long[] update counts"])
    res -- yes --> bex(["PgBatchException:<br/>counts for the committed prefix --<br/>the failing window rolled back<br/>as a unit (chunk-atomic)"])
```

The JDBC layer maps this onto `java.sql`:

- `PreparedStatement.executeBatch` -> this batch facade.
- Plain `Statement.executeBatch` (heterogeneous SQL) -> `PgPipeline` with one
  `sync()` per window; `BatchUpdateException.getUpdateCounts()` reports only
  prior fully-committed windows. Multi-statement entries fall back to the
  legacy sequential loop (extended-protocol `Parse` rejects them).

Measured effect (ADR-0019, loopback, 512 heterogeneous entries): sequential
loop 857 ms -> pipelined 25 ms (pgjdbc: 22 ms).
