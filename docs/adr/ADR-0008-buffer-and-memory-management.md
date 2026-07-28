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

## Amendments

- **The message cap defaults to 1 GiB, not to unlimited (2026-07-28, audit).**
  "Defaults are unlimited" above describes what was decided, not what shipped.
  `SizeLimits.defaults()` caps a whole message at
  `FrameReader.DEFAULT_MAX_MESSAGE_LENGTH` (1 GiB) and leaves
  `maxSingleValueLength` unlimited; `SizeLimits.unlimited()` is the explicit
  opt-out. The change was deliberate and is the safer default -- an unbounded
  message length is an accumulation-buffer denial of service against any client
  that trusts a length prefix -- but it inverts this ADR's stated default and
  was never written down here. It is recorded now rather than reverted: 1 GiB is
  far above any legitimate message, so the compatibility argument the original
  default rested on does not apply at that size.

- **Outbound buffering is bounded too (2026-07-28, audit R4).** This ADR speaks
  only about inbound size limits. The all-or-nothing multi-statement batch
  (ADR-0021) buffers its whole section before flushing, because it cannot flush a
  window early without breaking its atomicity, so it now refuses past a
  heap-scaled ceiling (`PipelinedExchange.MAX_BUFFERED_SECTION_BYTES`) instead of
  growing the outbound buffer until the JVM dies. That ceiling is not part of
  `SizeLimits` and is not configurable: it is a guard against an
  OutOfMemoryError, not a policy knob. If a configurable outbound cap is ever
  wanted -- the pipeline's cumulative read-ahead is the other candidate -- it
  belongs here, beside the inbound ones.
