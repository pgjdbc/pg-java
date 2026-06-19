# ADR-0008: Buffer and memory management

Status: Accepted

## Context

A field length on the wire is an int32 (up to ~1 GB), so a single value can be
huge, and a hostile or buggy server can claim an enormous length. Across many
connections, native (direct) buffers risk native-memory blowup. The driver needs
bounded, configurable memory behavior that fails fast on oversized input.

## Decision

Heap buffers, bounded and reused, with optional pre-read size limits enforced
before any body is read.

- Per-connection read/write buffers are heap `byte[]`/`ByteBuffer` (not direct),
  to avoid native-memory blowup across many connections; sizing and growth are
  bounded and configurable.
- Large single values are unavoidable and are not streamed; the codec
  materializes them. To bound memory the connection exposes optional size limits
  enforced before the body is read: the incoming length prefix (message length
  and per-field/`DataRow` length) is checked against the cap before any buffer
  grows, so an oversized value fails fast instead of allocating gigabytes.
- Defaults are unlimited. Applications expecting hostile/buggy servers, or wanting
  fail-fast on unexpectedly large rows, set a max-message and/or max-single-value
  limit.
- Buffers are reused across messages where clarity allows; big transient
  allocations are released promptly.

## Consequences

- Memory is bounded and configurable; oversized input fails fast, before
  allocation, rather than OOM-ing.
- Heap buffers keep native memory predictable across many connections.
- The default (unlimited) preserves compatibility; hardening is opt-in.
- Single-value (LOB-style) streaming remains an open question (see ADR-0005).
