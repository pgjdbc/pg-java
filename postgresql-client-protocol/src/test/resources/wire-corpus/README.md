# Wire-compatibility corpus

A structured, named set of PostgreSQL protocol byte fixtures shared across the
protocol module's tests (ADR-0003). Subsequent phases add fixtures here rather than
scattering ad hoc byte arrays through individual test classes.

## Layout

- `manifest.tsv` enumerates every fixture with its framing and validity metadata.
  The loader (`WireCorpus`) and `WireCorpusTest` read this manifest.
- `backend/`, `frontend/` hold valid message fixtures by direction.
- `malformed/` holds fixtures that must be rejected (truncated/invalid framing).

## Fixture file format (`*.hex`)

Whitespace-separated hex byte pairs. Everything from a `#` to end of line is a
comment. Example:

```
# 'Q', length 13, "SELECT 1\0"
51 00 00 00 0d 53 45 4c 45 43 54 20 31 00
```

## Provenance

The initial fixtures are hand-derived from the PostgreSQL protocol message-format
specification (protocol 3.0 and 3.2). They are deliberately independent of this
module's own encoder so a codec bug cannot agree with itself.

The `auth-sasl*`, `parse-complete`, `bind-complete`, `row-description-2col`,
`data-row-2col`, `no-data` and `copy-*` fixtures were **captured from a real
PostgreSQL 17 server** (2026-07-28) and keep that independence for the same reason:
they are the server's own bytes. Only the backend direction was recorded -- frontend
messages would be this driver's own encoder output, which would defeat the purpose,
and not capturing the frontend direction also means no client credential was ever
written to a file here.

To recapture, put a byte-tee TCP proxy between a client and a server, point a session
at the proxy, and record only the backend-to-frontend stream:

1. start a throwaway server with `scram-sha-256` auth (the `auth-sasl*` fixtures need it);
2. run a session through the proxy that does: a simple-query DDL statement, a
   parameterized `SELECT ?::int, ?::text` (Parse/Bind/Describe acks, RowDescription,
   DataRow), a parameterized `INSERT` (NoData), then `COPY ... FROM STDIN` and
   `COPY ... TO STDOUT`;
3. split the recorded stream on the 1-byte type + 4-byte length framing and save the
   messages of interest, one per `.hex` file, with a comment naming the message.

A capture is a snapshot of one server version's choices (parameter set, nonce lengths,
`RowDescription` table/attnum values), which is exactly what makes it useful and also
why these files are not regenerated routinely.

Still missing, and worth adding when there is a source for them: `ParameterDescription`
(needs a Describe-statement rather than Describe-portal round trip) and PgBouncer/proxy
paths.
