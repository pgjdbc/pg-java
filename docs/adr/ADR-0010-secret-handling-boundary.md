# ADR-0010: Secret-handling boundary

Status: Accepted

## Context

Passwords and other secrets pass through the driver. Java `String` cannot be
cleared and may live arbitrarily long in the heap, but JDBC delivers passwords as
`String` via `Properties`/URL. The driver should minimize secret lifetime and
never log secrets, without making promises it cannot keep.

## Decision

Clearable secrets at our boundaries, converting `String` inputs to clearable form
as early as possible, with honest limits.

- Core APIs accept clearable secrets (`char[]`/`byte[]`/`Supplier`), zero
  driver-owned copies after use, and clear outbound auth buffers after flush where
  feasible.
- The JDBC boundary, where `String` passwords arrive via `Properties`/URL,
  converts to a clearable form as early as possible and cannot erase the caller's
  `String`; password-bearing URLs are redacted in logs and `toString`.
- We make no promise that the Java heap never transiently holds a password; we
  minimize lifetime and exposure.

## Consequences

- Native-API callers can keep secrets out of long-lived immutable `String`s.
- Secrets are never logged; password-bearing URLs are redacted.
- The promise is honest: minimized exposure, not a guarantee about the heap.
