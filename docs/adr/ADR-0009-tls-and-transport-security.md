# ADR-0009: TLS and transport security

Status: Accepted

## Context

Transport security must be first-class and safe by default. libpq and pgjdbc
disagree on what `ssl=true` means (libpq does not validate for that spelling;
pgjdbc validates), and channel binding adds downgrade-protection concerns. PG17+
adds direct TLS negotiation.

## Decision

A full `sslmode` spectrum whose **default is `prefer`** (matching libpq: opportunistic
TLS with a plaintext fallback and no server authentication), direct TLS gated to
require-or-stronger, comprehensive trust material, and a channel-binding policy. Full
validation (`verify-ca`/`verify-full`) is available and recommended but not imposed as the
default, which would break connections to the many servers without a trusted certificate.

- `sslmode` spectrum: disable, allow, prefer, require, verify-ca, verify-full
  (with the prefer/allow reconnect dance). **The default is `prefer`** (with
  `channelBinding=prefer` and `require_auth` unset): opportunistic, non-validating, and
  libpq-compatible. Security-sensitive deployments must set `verify-full` +
  `channel_binding=require` for authenticated TLS.
- `ssl=true` semantics: validate certificate AND hostname (pgjdbc behavior), not
  libpq's non-validating default for that spelling. Divergence documented per
  ADR-0004.
- Direct TLS: support `sslnegotiation=direct` (PG17+), starting TLS immediately
  and skipping the `SSLRequest` round trip; permitted only with `sslmode=require`
  or stronger.
- Trust material: system trust store or local CA file; client cert/key for mutual
  TLS; CRL support; SNI on by default; configurable TLS min/max version; a hook
  for a custom `SSLContext`/`SSLSocketFactory`.
- Channel binding: a `channelBinding` policy with `disable`/`prefer`/`require`;
  `require` refuses non-PLUS SCRAM (downgrade protection) and requires TLS, using
  `tls-server-end-point`.
- A `require_auth`-style policy: require or reject specific authentication methods
  (e.g. forbid cleartext/MD5). MD5 is supported but documented as deprecated by
  the server; the knob lets deployments refuse it.

## Consequences

- **Not** validating by default: the default `sslmode=prefer` / `channelBinding=prefer`
  matches libpq (opportunistic TLS, no server authentication, plaintext fallback). Where a
  knob is genuinely ambiguous (`ssl=true`) the safer interpretation (verify-full) is chosen
  and the divergence is documented (ADR-0004). Authenticated TLS is opt-in via `verify-full`
  + `channel_binding=require`. A connect-time `WARN` is emitted (N2.3) whenever a session
  ends up unauthenticated -- plaintext (except an explicit `sslmode=disable` or a local Unix
  socket) or encrypted-but-unvalidated TLS (`require`/`prefer`/`allow`) -- so `require`
  **encrypts but does not authenticate** the server.
- Negative cases (hostname mismatch, expired/untrusted cert, downgrade attempts)
  are first-class tests (ADR-0003).
- Channel binding and `require_auth` give deployments real downgrade protection.
