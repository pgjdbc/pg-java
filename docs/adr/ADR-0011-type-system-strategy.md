# ADR-0011: Type-system strategy

Status: Accepted

## Context

PostgreSQL's text formats depend on session settings (encoding, date/interval
style), and binary formats for complex types can change across server versions.
Decoding correctly requires controlling these assumptions and choosing binary
versus text deliberately. User-defined type OIDs are per-database.

## Decision

Force safe session defaults, prefer binary only for stable built-ins, and cache
user types per-database with invalidation.

- Force safe session defaults by default: `client_encoding=UTF8`, `DateStyle=ISO`,
  `IntervalStyle=iso_8601` (with an opt-out for callers who must preserve server
  settings). This avoids parsing arbitrary text formats.
- How they are enforced: send them as `StartupMessage` parameters where the server
  accepts them; otherwise fold into `options=-c ...`; verify via the resulting
  `ParameterStatus`, and re-assert with a post-auth `SET` if the reported value
  differs. If the server refuses or cannot honor a required setting, fail the
  connection with a clear error rather than silently decoding against a wrong
  assumption. A user-supplied value that conflicts with a forced default is
  rejected unless the opt-out is set, in which case the driver honors the user
  value and relaxes the corresponding decoding guarantee.
- Conservative binary policy: use binary format only for stable built-in types;
  fall back to text for complex/user-defined types, because binary representations
  for complex types may change across server versions and text is more portable.
- typmod handling for numeric/time/timestamp/varchar/bit; unknown parameter typing
  (especially untyped nulls; a `setString` policy choosing varchar vs unspecified);
  domain-over-array, array-over-domain, enum arrays, composite arrays.
- Type-cache invalidation after DDL and `search_path` changes; the cache is
  per-connection/per-database (user OIDs are not global).

## Consequences

- Decoding runs against known, controlled session settings or fails loudly.
- Binary is used where it is safe and stable; text covers the rest portably.
- User-defined types are resolved correctly per-database and re-resolved after
  DDL/`search_path` changes.

## Amendments

- **The opt-out relaxes value decoding only; wire strings stay UTF-8
  (2026-07-28, audit R10).** "Honors the user value and relaxes the
  corresponding decoding guarantee" above scopes the relaxation too widely.
  What follows the session `client_encoding` is the encoding and decoding of
  *values*. Everything the protocol module writes and reads around them --
  SQL text, identifiers, statement and portal names on the way out; column
  names, `ParameterStatus`, and error and notice fields on the way in -- is
  UTF-8 by construction (`PgWriteBuffer.writeCString`, `PgReadBuffer.
  readCString`), whatever the session says. This ADR never stated that, and
  the code has always worked this way.

  It is invisible under every `client_encoding` PostgreSQL actually offers,
  because they all agree with ASCII on the low 128 code points, so it can
  only bite a session that both sets `forceSessionDefaults(false)` and carries
  non-ASCII text in an identifier, in SQL, or in a diagnostic field under an
  encoding that re-encodes ASCII. `SessionBootstrap.nonAsciiEncodingWarning`
  now says so at connect time instead of leaving it silent.

  Threading a `Charset` through the protocol buffers is the fix that would
  remove the caveat rather than document it. It is deferred, not rejected: it
  reaches the startup and SASL exchanges too, which run before the session
  encoding is known. `docs/follow-up.md` records the scope.
