# The life of a query in pg-java

This traces `stmt.executeQuery("SELECT id, name FROM users")` from a
pgjdbc-compatible caller all the way to the wire and back. There are four
modules, and dependencies flow strictly one way:
`pgjdbc-compat -> jdbc -> core -> protocol`.

```
org.postgresql.*        postgresql-client-jdbc    postgresql-client           postgresql-client-protocol
(compat shim)           (java.sql.*)              (native driver)             (sans-I/O codec)
   Driver ----proxy---> PgConnection ---------->  CoreConnection ---------->  Query/Parse/Bind...
   (vendor ring)         PgStatement               WireChannel <-> Transport   FrameWriter/Reader
                        PgResultSet <----------   PgResultStream (pull cursor) ProtocolEncoder/Decoder
```

References here are `File.method()`, not line numbers. An earlier revision of
this doc cited line numbers and every one of them had rotted; method names are
greppable and survive edits.

## Stage 0 - The compat shim is a thin vendor ring, not a second driver

The `org.postgresql` layer exists so a pgjdbc app can keep its imports and its
casts. `org.postgresql.Driver.connect()` delegates to a real
`org.postgresql.client.jdbc.PgDriver`, then wraps the resulting connection in a JDK
dynamic `Proxy` (`CompatConnections.wrap`) that implements `Connection`,
`PGConnection`, `org.postgresql.jdbc.PgConnection`, and
`org.postgresql.core.BaseConnection` at once - so ported code that casts to any of
them, or calls `unwrap(PGConnection.class)`, works.

The proxy serves only pgjdbc *vendor* methods (`getBackendPID`,
`getNotifications`, `getCopyAPI`, ...) from `CompatConnectionView`. Everything on
`java.sql.Connection` forwards to the native JDBC connection unchanged
(`CompatConnections.Handler.invoke`), with two things layered on the way through:
`SQLException`s are reshaped into `PSQLException` (honoring
`logServerErrorDetail`), and `CompatTypes.install` maps the built-in types onto
their `org.postgresql.*` shapes (interval, geometric, ...) at connect time so
`getObject` matches pgjdbc.

`createStatement`/`prepareStatement` return a further proxy (`CompatStatements`)
implementing the statement's JDBC interface plus `PGStatement`, and result sets
get one too (`PgResultSets`). These carry vendor state and shaping only - prepare
threshold, `hstore` binding, `PGobject` reads - and forward the actual work
downward. So the compat layer adds a ring of vendor surface at each level, but
`stmt.executeQuery(...)` still lands in `postgresql-client-jdbc` to do the query.

## Stage 1 - The JDBC layer translates SQL and hands off (`PgStatement`)

`java.sql.Statement` is `org.postgresql.client.jdbc.PgStatement`. The statement was
created by `PgConnection.createStatement(...)`, which cached the core handle
(`this.core = connection.core()`).

`executeQuery` delegates to `execute` -> `doExecute`, which is where JDBC-isms
get stripped and the core is called:

```java
// PgStatement.doExecute
String native_ = rewrite(sql);           // SqlParser: strip JDBC {escape} syntax -> native SQL
applyQueryTimeout();                     // -> core.setQueryTimeout(...)
return consume(core.execute(native_));   // <-- THE CORE CALL (simple protocol)
```

Two things to note:

- A plain `Statement` (no bind parameters) calls **`core.execute(String)`** -
  the *simple* query protocol.
- A `PgPreparedStatement` instead calls `core.execute(nativeSql, values)` or
  `core.execute(nativeSql, values, fetchSize)` - the *extended* protocol
  (covered in Stage 3b).

### Where the result goes: buffered by default, streamed on request

`PgStatement.consume(PgResultStream)` decides ResultSet-vs-update-count purely by
`stream.metadata().columnCount() > 0`. What it does with a row result is decided
by `PgStatement.shouldMaterialize()`, and **the default is to buffer**:

```java
// PgStatement.shouldMaterialize -- true means "drain now", false means "stream"
resultSetType != TYPE_FORWARD_ONLY      // scrollable: the cursor must move freely
    || resultSetConcurrency == CONCUR_UPDATABLE  // updatable: edits apply to a copy
    || fetchSize == 0                   // the default
    || connection.getAutoCommit();      // no transaction to bound a portal
```

This is the ADR-0005 JDBC amendment, and it is deliberate: draining returns the
connection to idle immediately, so result sets from different statements on one
connection can be read interleaved - the model the JDBC spec prescribes and what
applications written against pgjdbc rely on, since pgjdbc also reads the whole
result up front unless a nonzero fetch size opts into cursor mode. **Streaming is
the opt-in path**, and it needs all of: forward-only, read-only, `fetchSize > 0`,
and autocommit off (matching pgjdbc's cursor-mode rule, so `fetchSize` stays a
harmless hint under autocommit rather than a "connection is busy" trap).

The two buffered forms differ in what they retain:

- **`BufferedResultStream.drain`** (read-only) keeps each row's **raw column
  bytes** (`DataRow.detach`) and decodes lazily per getter through the same
  `SimpleRow` codec path the live cursor uses. So a buffered `getString` is
  byte-for-byte what the streaming path would return, an unread column is never
  decoded, and one undecodable value (`numeric 'NaN'`) does not fail the query at
  drain time.
- **`MaterializedResultStream.drain`** (updatable) keeps decoded `Object[]` rows,
  because `updateRow`/`insertRow` edit an in-memory copy.

Only the streaming path hands the live core stream to the result set
(`new PgResultSet(this, stream)`) and registers it with
`PgConnection.trackStreamingResult`, so a transaction boundary closes the open
cursor per the JDBC rules.

The core primitive underneath is unchanged in all cases: a pull cursor that
never buffers. The buffering is a JDBC-layer policy applied on top of it.

## Stage 2 - The core opens the transaction and sends the message (`CoreConnection`)

`CoreConnection.execute(String)` is the native entry point:

```java
requireOpen(); requireIdle();             // connection-busy contract (ADR-0005)
recoverAutosave();                        // autosave=always: undo a failed statement
invalidateCachesForSessionCommand(sql);   // SET search_path / DISCARD / DEALLOCATE ALL
ensureTransactionOpen();                  // lazy BEGIN when autocommit is off
return sendArmed(disarm -> {              // arms the query timeout, un-busies on a failed send
    channel.send(new Query(sql));         // build a protocol Query message ('Q') and flush it
    busy = true;
    return new SimpleQueryResultStream(this, sql, disarm);
});
```

Key design points here:

- **Connection-busy contract:** `requireIdle()` enforces that only one result
  stream is open at a time. `busy = true` stays set until the stream is
  drained/closed. This is what makes "pull-first, never buffer" safe on a single
  socket. `requireIdle()` is also the idle boundary that flushes any statement
  deallocations deferred while a stream was open.
- The return happens *immediately after the send* - before any rows are read.
  The stream object is the pull cursor.
- `sendArmed` owns the failure path: if the send or the stream's `prime()`
  throws, the connection is un-busied and the query timeout disarmed, so a
  failure during priming cannot leave the connection busy forever.

### The wire channel and transport

`channel` is a `WireChannel` that owns a reused `ProtocolEncoder` and
`ProtocolDecoder` for the connection's whole life. `WireChannel.send(...)` has
fixed-arity overloads for one through five messages (the Parse/Bind/Describe/
Execute/Sync sequence and its subsets), so a steady-state execute allocates no
varargs array:

```java
beginSend();                          // encoder.reset()
encoder.write(a).write(b)...;         // each message encodes itself into the buffer
flush();                              // encoder.drainTo(transport::writeAndFlush)
```

`Transport` is the socket abstraction (`SocketTransport` for TCP, plus
`TlsTransport`/`UnixSocketTransport`). The **only lock on the query path** is a
`ReentrantLock writeLock` inside `SocketTransport` guarding `write`/`flush`. It is
deliberately *not* `synchronized`, so a virtual thread blocked on socket I/O is
never pinned to its carrier (ADR-0001) - a rule the whole shipped tree is scanned
for by `NoSynchronizedSourcePolicyTest`. Reads are unlocked: only one thread reads
a connection at a time by the busy contract.

## Stage 3a - Encoding on the wire (`postgresql-client-protocol`)

The protocol module is a pure **sans-I/O codec**: records in, bytes out, no
sockets. Every frontend message is a `record` implementing the sealed
`FrontendMessage` interface, and each encodes *itself* (no central encode
switch):

```java
// Query.encode
writer.beginMessage(MessageType.Frontend.QUERY);   // type byte 'Q'
writer.buffer().writeCString(sql);                 // UTF-8 + NUL terminator
writer.endMessage();
```

`FrameWriter` handles the PostgreSQL envelope - **type byte, then a 4-byte
length placeholder, then body, then back-fill the length**:

```java
buf.writeByte(type);
openLengthPosition = buf.reserveInt();               // reserve 4 bytes
// ... body written ...
int length = buf.length() - openLengthPosition;      // length counts itself + body, NOT the type byte
buf.setInt(openLengthPosition, length);              // patch it in
```

For `SELECT id, name FROM users` the bytes on the wire are:

```
'Q'  00 00 00 21   S E L E C T ... u s e r s  00
 |   \---------/   \------------------------/
type  length=33     the SQL, NUL-terminated
```

## Stage 3b - The extended protocol (prepared statements)

When the caller used a `PreparedStatement`, `CoreConnection.execute(sql, params,
fetchSize)` runs the extended protocol. `ParameterEncoder` resolves each Java
parameter to a codec and a declared type OID; the values themselves are written
**write-through**, straight into the outbound buffer as the `Bind` is encoded,
with no intermediate `byte[][]`.

Which path runs depends on whether the statement has been promoted
(ADR-0012, `CoreConnection.executeCached`):

- **Below `prepareThreshold` (default 5) - `executeUnnamed`.** One flush, no
  server-side state:
  ```java
  channel.send(parse, bind, Describe.UNNAMED_PORTAL, Execute.UNNAMED_UNLIMITED, Sync.instance());
  // or, when fetchSize > 0, Execute("", fetchSize) + Flush.instance() instead of Sync
  ```
  Result column types are unknown until the `Describe` reply, so the Bind asks
  for the uniform format (`ResultFormatPolicy.forUnknownColumns`) - in practice
  text.
- **At or above the threshold - `executePreparedInternal`.** The statement is
  Parsed and Described once (`CoreConnection.prepare`) and cached per
  (SQL, `search_path`, parameter-OID vector). Every later execute sends only
  **Bind + Execute + Sync**: no Parse, and no portal `Describe`, because the
  statement's result metadata and its per-column result-format vector were both
  computed at prepare time. That vector is where binary result formats come from
  (`ResultFormatPolicy.forColumns`), so the promoted path is also the path that
  goes binary.
- A cached plan invalidated by DDL (SQLSTATE `0A000`) or a statement that vanished
  server-side (`26000`) is dropped and transparently re-prepared once - unless the
  transaction is already FAILED, where the retry would only mask the real error.
- `QueryMode.SIMPLE` rejects server-side parameters outright and falls back to
  `execute(sql)`; `unnamed-only` keeps the unnamed path and never promotes (the
  pooler-compatible mode, ADR-0013).
- `fetchSize > 0` swaps the trailing `Sync` for a `Flush`, so the server leaves
  the portal open; on `PortalSuspended` the stream issues another bounded
  `Execute` + `Flush`, deferring `Sync` until drain.

Both `execute` overloads return a `PgResultStream` - a `SimpleQueryResultStream`
or `ExtendedQueryResultStream`, both subclasses of the abstract
**`PullResultStream`**. From here the read path is identical.

## Stage 4 - Priming: reading the result shape

The stream constructor calls `prime()` (a template method) *before returning to
the caller*, so `stream.metadata()` is populated by the time Stage 1's
`consume()` inspects `columnCount()`.

`SimpleQueryResultStream.prime()` pulls messages until it has the row shape:

- `RowDescription` -> builds `metadata` (`SimpleRowMetadata.of(...)`)
- or `CommandComplete` / `EmptyQueryResponse` (a statement with no result set)
- or `ErrorResponse` (raised as an exception)

`ExtendedQueryResultStream` has two priming modes. The unnamed path consumes
`ParseComplete` + `BindComplete`, then the same `RowDescription`/`NoData`/
`CommandComplete`. The promoted path (`primeWithoutDescribe`) has its metadata
already, so it reads only as far as `BindComplete` before handing rows to the
cursor.

`PullResultStream.start()` then allocates the transient `SimpleRow` - but only if
the result has columns and has not already ended, so a command-only or zero-row
result allocates no row at all. A result that completed during priming releases
the connection right there, so a caller need not `close()` a stream that yielded
nothing.

### The read loop and decode

Every read ultimately goes through `WireChannel.next()` - the one place bytes
come off the socket:

```java
BackendMessage message = decoder.next();
while (message == null) {                      // decoder needs more bytes
    int n = decoder.fillFrom(transport::read); // read STRAIGHT into the framing buffer
    if (n < 0) throw new PgConnectionException("server closed the connection");
    message = decoder.next();
}
return message;
```

Note there is no staging array: `FrameReader.fillFrom` hands the transport the
writable tail of its own accumulation buffer (guaranteeing at least a 32 KiB
window first), so a bulk result costs one copy fewer per read than a
`feed(byte[])` caller would pay.

`ProtocolDecoder` -> `FrameReader.nextTypedFrameReused()` splits the stream into
frames. `FrameReader` validates each length prefix against a `maxMessageLength`
cap **before** buffering the body (a DoS guard, ADR-0008), and returns a `Frame`
that is a **zero-copy view** into the shared accumulation buffer - and a *reused*
`Frame` instance, so a steady-state connection allocates neither a `Frame` nor a
`PgReadBuffer` per message. Decode dispatch is the mirror image of encode: a
single **switch over the type byte** (`ProtocolDecoder.decodeBody`) routing to
each record's static `decode`:

```
'T' -> RowDescription.decode   'D' -> DataRow.decode
'C' -> CommandComplete.decode  'Z' -> ReadyForQuery.decode   'E' -> ErrorResponse.decode
```

(Encode is per-record because the caller already holds the typed object; decode
is a switch because the type byte is the only discriminator the wire gives you.)

## Stage 5 - Pulling rows one at a time

Now control is back in the JDBC `PgResultSet`, and the application loops
`rs.next()`. In cursor mode that maps 1:1 onto the core cursor
(`PgResultSet.next()` -> `stream.next()` + `stream.currentRow()`); in the default
buffered mode it walks the already-drained rows. Either way the getters funnel
through the same decode path (Stage 5b).

`PullResultStream.next()` reads exactly enough off the wire to produce one row:

```java
BackendMessage message = pull();
switch (message) {
    case DataRow dataRow      -> { checkValueLengths(dataRow); row.update(dataRow); return true; }
    case CommandComplete c    -> { summary = SimpleResultSummary.of(c); completeAndRelease(); return false; }
    case PortalSuspended p    -> { if (onPortalSuspended()) continue; ... }   // fetchSize batches
    case ErrorResponse error  -> failAndDrain(error);
    ...
}
```

`pull()` transparently intercepts async messages (`NoticeResponse`,
`ParameterStatus`, `NotificationResponse`) and routes them back to the
connection, so the row loop only ever sees row-relevant messages. A
`ParameterStatus` for `client_encoding`/`TimeZone`/`DateStyle` rebuilds the
session state, and the connection's cached `CodecContext` with it.

**The transient-row model (ADR-0005):** there is a single reused `SimpleRow`;
`row.update(dataRow)` just re-points it at the new `DataRow`. The `DataRow` keeps
the shared frame buffer plus per-column offset/length arrays (length `-1` = SQL
NULL), materializing nothing. The `Row` is valid only until the next `next()`;
retaining data requires an explicit copy - which is exactly what
`BufferedResultStream.drain` does with `DataRow.detach()` when the JDBC layer
buffers.

### Stage 5b - Decoding a column value

The JDBC getters funnel through `PgResultSet.read(col, RowReader)` into core
`Row` methods (`Row::getString`, `Row::getInt`, `Row::getObject`, ...).
`SimpleRow` decodes lazily and allocation-free where it can:

- **Text columns:** read straight from `dataRow.payload()` at the column's
  offset/length. `getInt`/`getLong` parse ASCII digits in place via
  `AsciiNumbers` - no intermediate `String`.
- **Binary columns / `getObject`:** resolve a codec by the column's type OID and
  call `codec.decode(slice, format, codecContext)`.

Crucially, the `DataRow` carries **only raw bytes** and does not itself know text
vs binary - that format code lives in the `RowDescription`'s
`FieldDescription.formatCode` (0=text, 1=binary), which is why priming had to
read the `RowDescription` first (or, on the promoted path, why the prepared
statement carries its metadata forward).

## Stage 6 - Draining and releasing the connection

When `next()` sees `CommandComplete`, it calls
`PullResultStream.completeAndRelease()`: it drains to `ReadyForQuery` (the `'Z'`
message, whose byte carries the transaction status), then calls
`CoreConnection.onQueryComplete(status)`, which clears `busy` and shrinks the
inbound framing buffer if one large row grew it. The connection is idle again and
ready for the next query.

`completeAndRelease` is idempotent and is also what `close()` calls, so early
close and full consumption converge on the same end state. Two refinements worth
knowing:

- A trailing `ErrorResponse` seen *while draining* (a later statement of a
  multi-statement simple query failing after an earlier `CommandComplete`) is
  captured, not thrown mid-drain. It is rethrown once the cycle has finished and
  the connection is released, so the error is never silently discarded and the
  connection is not falsely marked broken.
- On the JDBC side `PgResultSet.close()` additionally calls `warmUpUserTypes()`:
  now that the connection is idle, any unresolved column type OID is resolved
  through the catalog once (per connection) so the *next* query decodes
  user-defined enums/domains/composites properly instead of falling back to text.
  It is skipped inside an explicit transaction so it cannot inject reads into a
  caller's transaction.

## The round trip in one line each

1. `org.postgresql.Driver` proxy -> native `PgConnection.createStatement`
   (compat adds vendor surface, forwards the JDBC calls).
2. `PgStatement.executeQuery` -> `rewrite(sql)` -> `core.execute(native_)`.
3. `CoreConnection.execute` -> busy check, cache invalidation, lazy BEGIN ->
   `channel.send(new Query(sql))`.
4. `WireChannel` -> `ProtocolEncoder`/`FrameWriter` -> `'Q' + len + sql` ->
   `SocketTransport.writeAndFlush` (under `writeLock`, virtual-thread-safe).
5. `SimpleQueryResultStream.prime()` -> `WireChannel.next()` reads bytes ->
   `FrameReader`/`ProtocolDecoder` -> `RowDescription` builds `metadata`.
6. `PgStatement.consume` sees `columnCount() > 0` -> by default
   `BufferedResultStream.drain(...)` (raw bytes retained, lazily decoded), or in
   cursor mode `new PgResultSet(this, stream)` over the live stream.
7. `rs.next()` -> a buffered row, or `PullResultStream.next()` decoding one
   `DataRow` and re-pointing the transient `SimpleRow`; `rs.getInt(1)` decodes a
   column in place.
8. `CommandComplete` -> drain to `ReadyForQuery` -> `onQueryComplete` clears
   `busy`; connection reusable.

One socket, one write lock, and no background reader on the query path - the
`ResultSet` is a thin skin over a wire-level pull cursor, with the JDBC layer's
default buffering (ADR-0005's amendment) sitting between them so statements can
interleave the way JDBC callers expect. (LISTEN/NOTIFY is the one place a
background reader exists: `BackgroundListener` dedicates a connection to a
virtual thread, and that connection rejects queries while it is listening.)

## Key files by layer

- **pgjdbc-compat:** `org/postgresql/Driver.java`, `CompatConnections.java`,
  `CompatConnectionView.java`, `CompatStatements.java`, `PgResultSets.java`
- **jdbc:** `PgStatement.java`, `PgPreparedStatement.java`, `PgResultSet.java`,
  `PgConnection.java`, `MaterializedResultStream.java`, `SqlParser.java`
- **core:** `CoreConnection.java`, `WireChannel.java`, `PullResultStream.java`,
  `SimpleQueryResultStream.java`, `ExtendedQueryResultStream.java`,
  `BufferedResultStream.java`, `SimpleRow.java`, `ParameterEncoder.java`,
  `transport/SocketTransport.java`
- **protocol:** `ProtocolEncoder.java`, `ProtocolDecoder.java`,
  `framing/FrameWriter.java`, `framing/FrameReader.java`,
  `message/Query.java`, `message/DataRow.java`, `message/RowDescription.java`,
  `MessageType.java`

Related ADRs: ADR-0001 (I/O and concurrency), ADR-0005 (pull-first streaming,
**including the JDBC-materializes amendment**), ADR-0008 (buffer/memory),
ADR-0012 (prepared statement and query-mode policy), ADR-0013 (pooler
compatibility).
