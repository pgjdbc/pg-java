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
module's own encoder so a codec bug cannot agree with itself. They may be augmented
with traffic captured from libpq/Wireshark/psql and from PgBouncer/proxy paths.
