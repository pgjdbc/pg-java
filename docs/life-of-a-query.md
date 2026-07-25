# The life of a query in pg-java

This traces `stmt.executeQuery("SELECT id, name FROM users")` from a
pgjdbc-compatible caller all the way to the wire and back. There are four
modules, and dependencies flow strictly one way:
`pgjdbc-compat -> jdbc -> core -> protocol`.

```
org.postgresql.*        postgresql-client-jdbc            postgresql-client                 postgresql-client-protocol
(compat shim)           (java.sql.*)            (native driver)             (sans-I/O codec)
   Driver ----proxy---> PgConnection ---------> CoreConnection ---------->  Query/Parse/Bind...
   (pass-through)       PgStatement             WireChannel  <-> Transport  FrameWriter/Reader
                        PgResultSet <---------- PgResultStream (pull cursor) ProtocolEncoder/Decoder
```

## Stage 0 - The compat shim is (almost) a no-op

The `org.postgresql` layer exists only so a pgjdbc app can keep its imports.
`org.postgresql.Driver.connect()` delegates to a real
`org.postgresql.client.jdbc.PgDriver`, then wraps the resulting connection in a JDK
dynamic `Proxy` (`PgConnections.wrap`, `PgConnections.java:25`). That proxy
routes only pgjdbc *vendor* methods (`getBackendPID`, `getNotifications`, ...)
to `PgConnectionImpl`; **`createStatement`, `prepareStatement`, and everything
else on `java.sql.Connection` fall straight through to the native JDBC
connection** (`Handler.invoke`, `PgConnections.java:68`).

So there is no compat-specific `Statement` or `ResultSet`.
`stmt.executeQuery(...)` is a plain proxy pass-through into `postgresql-client-jdbc`.

## Stage 1 - The JDBC layer translates SQL and hands off (`PgStatement`)

`java.sql.Statement` is `org.postgresql.client.jdbc.PgStatement`. The statement was
created by `PgConnection.createStatement(...)`, which cached the core handle:
`this.core = connection.core()` (a `CoreConnection`, `PgStatement.java:52`).

```java
// PgStatement.java:71
public ResultSet executeQuery(String sql) throws SQLException {
    if (!execute(sql)) { ... throw new SQLException("executeQuery ... does not return a result set"); }
    return currentResultSet;
}
```

`execute` -> `doExecute` is where JDBC-isms get stripped and the core is called
(`PgStatement.java:100`):

```java
String native_ = rewrite(sql);           // SqlParser: strip JDBC {escape} syntax -> native SQL
applyQueryTimeout();                       // -> core.setQueryTimeout(...)
return consume(core.execute(native_));     // <-- THE CORE CALL (simple protocol)
```

Two things to note:

- A plain `Statement` (no bind parameters) calls **`core.execute(String)`** -
  the *simple* query protocol.
- A `PgPreparedStatement` instead calls `core.execute(nativeSql, values)` or
  `core.execute(nativeSql, values, fetchSize)` - the *extended* protocol
  (covered in Stage 3b).

`consume(PgResultStream)` decides ResultSet-vs-update-count purely by
`stream.metadata().columnCount() > 0` (`PgStatement.java:126`). For a
forward-only, read-only `SELECT` it wraps the **live** core stream directly:
`new PgResultSet(this, stream)`. (A scrollable/updatable statement instead
eagerly buffers via `MaterializedResultStream.drain(stream)` - the only place
the "never buffer" rule is intentionally broken, because JDBC scroll semantics
demand it.)

## Stage 2 - The core opens the transaction and sends the message (`CoreConnection`)

`CoreConnection.execute(String)` is the native entry point
(`CoreConnection.java:142`):

```java
requireOpen(); requireIdle(); requireUsableTransaction();   // connection-busy contract (ADR-0005)
invalidateStatementCacheIfSessionCommand(sql);
ensureTransactionOpen();
Runnable disarm = armQueryTimeout();
channel.send(new Query(sql));      // build a protocol Query message ('Q') and flush it
busy = true;
return new SimpleQueryResultStream(this, sql, disarm);
```

Key design points here:

- **Connection-busy contract:** `requireIdle()` enforces that only one result
  stream is open at a time. `busy = true` stays set until the stream is
  drained/closed. This is what makes "pull-first, never buffer" safe on a single
  socket.
- The return happens *immediately after the send* - before any rows are read.
  The stream object is the pull cursor.

### The wire channel and transport

`channel` is a `WireChannel` that owns a reused `ProtocolEncoder`, a
`ProtocolDecoder`, and an 8 KB read buffer. `WireChannel.send(...)`
(`WireChannel.java:36`) encodes each message and flushes:

```java
encoder.reset();
encoder.writeAll(messages);              // message.encode(writer) per message
encoder.drainTo(transport::write);
transport.flush();
```

`Transport` is the socket abstraction (`SocketTransport` for TCP, plus
`TlsTransport`/`UnixSocketTransport`). The **only lock in the whole path** is a
`ReentrantLock writeLock` inside `SocketTransport` guarding `write`/`flush`
(`SocketTransport.java:34`). It is deliberately *not* `synchronized`, so a
virtual thread blocked on socket I/O is never pinned to its carrier
(ADR-0001). Reads are unlocked - only one thread reads a connection at a time by
the busy contract.

## Stage 3a - Encoding on the wire (`postgresql-client-protocol`)

The protocol module is a pure **sans-I/O codec**: records in, bytes out, no
sockets. Every frontend message is a `record` implementing the sealed
`FrontendMessage` interface, and each encodes *itself* (no central encode
switch):

```java
// Query.java:12
writer.beginMessage(MessageType.Frontend.QUERY);   // type byte 'Q'
writer.buffer().writeCString(sql);                  // UTF-8 + NUL terminator
writer.endMessage();
```

`FrameWriter` handles the PostgreSQL envelope - **type byte, then a 4-byte
length placeholder, then body, then back-fill the length**
(`FrameWriter.java:41`):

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

When the caller used a `PreparedStatement`,
`CoreConnection.execute(sql, params, fetchSize)` (`CoreConnection.java:178`)
runs the extended protocol instead. `ParameterEncoder` turns the Java params
into type OIDs + wire bytes, then a whole pipeline is sent in **one flush**
(`executeUnnamed`, `CoreConnection.java:201`):

```java
channel.send(parse, bind, Describe.portal(""), Execute.unlimited(""), Sync.instance());
// or, when fetchSize > 0, end with Execute("", fetchSize) + Flush.instance() instead of Sync
```

- `Bind` encodes SQL NULL as a column length of `-1`; result column formats
  (text/binary) are chosen by a `resultFormatPolicy`.
- Query-mode policy (ADR-0012) picks the path: `QueryMode.SIMPLE` rejects server
  params and falls back to `execute(sql)`; otherwise an LRU
  `PreparedStatementCache` may promote a statement to a *named* server prepare
  after `prepareThreshold` executions, with transparent re-prepare on SQLSTATE
  `0A000` ("cached plan must not change result type") after DDL.
- `fetchSize > 0` swaps the trailing `Sync` for a `Flush`, so the server leaves
  the portal open; on `PortalSuspended` the stream issues another bounded
  `Execute` + `Flush` to fetch the next batch, deferring `Sync` until drain.

Both `execute` overloads return a `PgResultStream` - a
`SimpleQueryResultStream` or `ExtendedQueryResultStream`, both subclasses of the
abstract **`PullResultStream`**. From here the read path is identical.

## Stage 4 - Priming: reading the result shape

The stream constructor calls `prime()` (a template method) *before returning to
the caller*, so `stream.metadata()` is populated by the time Stage 1's
`consume()` inspects `columnCount()`.

`SimpleQueryResultStream.prime()` (`SimpleQueryResultStream.java:23`) pulls
messages until it has the row shape:

- `RowDescription` -> builds `metadata` (`SimpleRowMetadata.of(...)`)
- or `CommandComplete` / `EmptyQueryResponse` (a statement with no result set)
- or `ErrorResponse` (raised as an exception)

(The extended stream's `prime()` first consumes `ParseComplete` +
`BindComplete`, then the same `RowDescription`/`NoData`/`CommandComplete`.)

### The read loop and decode

Every read ultimately goes through `WireChannel.next()` (`WireChannel.java:44`)
- the one place bytes come off the socket:

```java
BackendMessage message = decoder.next();
while (message == null) {                              // decoder needs more bytes
    int n = transport.read(readBuffer, 0, readBuffer.length);
    if (n < 0) throw new PgConnectionException("server closed the connection");
    decoder.feed(readBuffer, 0, n);                    // incremental framing
    message = decoder.next();
}
return message;
```

`ProtocolDecoder` -> `FrameReader.nextTypedFrame()` splits the stream into
frames. `FrameReader` validates each length prefix against a `maxMessageLength`
cap **before** buffering the body (a DoS guard, ADR-0008), and returns a `Frame`
that is a **zero-copy view** into the shared accumulation buffer - no per-message
copy. Decode dispatch is the mirror image of encode: a single **switch over the
type byte** (`ProtocolDecoder.decodeBody`, `ProtocolDecoder.java:111`) routing to
each record's static `decode`:

```
'T' -> RowDescription.decode   'D' -> DataRow.decode
'C' -> CommandComplete.decode   'Z' -> ReadyForQuery.decode   'E' -> ErrorResponse.decode
```

(Encode is per-record because the caller already holds the typed object; decode
is a switch because the type byte is the only discriminator the wire gives you.)

## Stage 5 - Pulling rows one at a time

Now control is back in the JDBC `PgResultSet`, and the application loops
`rs.next()`. Each call maps 1:1 onto the core cursor (`PgResultSet.next()`,
`PgResultSet.java:118` -> `stream.next()` + `stream.currentRow()`).

`PullResultStream.next()` (`PullResultStream.java:65`) reads exactly enough off
the wire to produce one row:

```java
BackendMessage message = pull();
switch (message) {
    case DataRow dataRow      -> { row.update(dataRow); rowAvailable = true; return true; }
    case CommandComplete c    -> { summary = SimpleResultSummary.of(c); completeAndRelease(); return false; }
    case PortalSuspended p    -> { if (onPortalSuspended()) continue; ... }   // fetchSize batches
    case ErrorResponse error  -> failAndDrain(error);
    ...
}
```

`pull()` transparently intercepts async messages (`NoticeResponse`,
`ParameterStatus`, `NotificationResponse`) and routes them back to the
connection, so the row loop only ever sees row-relevant messages.

**The transient-row model (ADR-0005):** there is a single reused `SimpleRow`;
`row.update(dataRow)` just re-points it at the new `DataRow`. The `DataRow`
itself is `record DataRow(byte[] payload, int[] offsets, int[] lengths)` - it
keeps the shared frame buffer plus per-column offset/length arrays (length `-1`
= SQL NULL), materializing nothing (`DataRow.decode`, `DataRow.java:23`). The
`Row` is valid only until the next `next()`; retaining data requires an explicit
copy.

### Decoding a column value

The JDBC getters funnel through `read(col, RowReader)` (`PgResultSet.java:211`)
into core `Row` methods (`Row::getString`, `Row::getInt`, `Row::getObject`,
...). `SimpleRow` decodes lazily and allocation-free where it can:

- **Text columns:** read straight from `dataRow.payload()` at the column's
  offset/length. `getInt`/`getLong` parse ASCII digits in place via
  `AsciiNumbers` - no intermediate `String`.
- **Binary columns / `getObject`:** resolve a codec by the column's type OID and
  call `codec.decode(slice, format, codecContext)`.

Crucially, the `DataRow` carries **only raw bytes** and does not itself know text
vs binary - that format code lives in the `RowDescription`'s
`FieldDescription.formatCode` (0=text, 1=binary), which is why priming had to
read the `RowDescription` first.

## Stage 6 - Draining and releasing the connection

When `next()` sees `CommandComplete`, it calls `completeAndRelease()`
(`PullResultStream.java:151`): it drains to `ReadyForQuery` (the `'Z'` message,
whose byte carries the transaction status), then calls
`connection.onQueryComplete(status)`, which clears `busy`
(`CoreConnection.java:816`). The connection is idle again and ready for the next
query.

On the JDBC side, `ResultSet.close()` -> `stream.close()` does the same cleanup
early: it drains/discards any remaining rows (or closes the open portal) and
restores the connection to a clean, reusable state. Draining is idempotent, so
early close and full-consumption converge on the same end state.

## The round trip in one line each

1. `org.postgresql.Driver` proxy -> native `PgConnection.createStatement`
   (compat is pass-through).
2. `PgStatement.executeQuery` -> `rewrite(sql)` -> `core.execute(native_)`.
3. `CoreConnection.execute` -> busy check, open txn ->
   `channel.send(new Query(sql))`.
4. `WireChannel` -> `ProtocolEncoder`/`FrameWriter` -> `'Q' + len + sql` ->
   `SocketTransport.write` (under `writeLock`, virtual-thread-safe).
5. `SimpleQueryResultStream.prime()` -> `WireChannel.next()` reads bytes ->
   `FrameReader`/`ProtocolDecoder` -> `RowDescription` builds `metadata`.
6. `PgStatement.consume` sees `columnCount() > 0` -> `new PgResultSet(this, stream)`.
7. `rs.next()` -> `PullResultStream.next()` -> decode one `DataRow` -> re-point
   the transient `SimpleRow`; `rs.getInt(1)` decodes a column in place.
8. `CommandComplete` -> drain to `ReadyForQuery` -> `onQueryComplete` clears
   `busy`; connection reusable.

The whole design is one socket, one lock (write-only), no background reader, and
no whole-result buffering - `ResultSet.next()` is a thin skin over a wire-level
pull cursor, exactly as ADR-0005 intends.

## Key files by layer

- **pgjdbc-compat:** `org/postgresql/Driver.java`, `PgConnections.java`,
  `PgConnectionImpl.java`
- **jdbc:** `PgStatement.java`, `PgPreparedStatement.java`, `PgResultSet.java`,
  `PgConnection.java`
- **core:** `CoreConnection.java`, `WireChannel.java`, `PullResultStream.java`,
  `SimpleQueryResultStream.java`, `ExtendedQueryResultStream.java`,
  `SimpleRow.java`, `transport/SocketTransport.java`
- **protocol:** `ProtocolEncoder.java`, `ProtocolDecoder.java`,
  `framing/FrameWriter.java`, `framing/FrameReader.java`,
  `message/Query.java`, `message/DataRow.java`, `message/RowDescription.java`,
  `MessageType.java`

Related ADRs: ADR-0001 (I/O and concurrency), ADR-0005 (pull-first streaming),
ADR-0008 (buffer/memory), ADR-0012 (prepared statement and query-mode policy).
