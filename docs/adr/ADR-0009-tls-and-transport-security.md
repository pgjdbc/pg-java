# ADR-0009: TLS and transport security

Status: Accepted

## Context

Transport security must be first-class and safe by default. libpq and pgjdbc
disagree on what `ssl=true` means (libpq does not validate for that spelling;
pgjdbc validates), and channel binding adds downgrade-protection concerns. PG17+
adds direct TLS negotiation.

## Decision

A full `sslmode` spectrum with validating defaults, direct TLS gated to
require-or-stronger, comprehensive trust material, and channel-binding policy.

- `sslmode` spectrum: disable, allow, prefer, require, verify-ca, verify-full
  (with the prefer/allow reconnect dance).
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

- Secure by default; the safer interpretation of ambiguous knobs is chosen and the
  divergence is documented.
- Negative cases (hostname mismatch, expired/untrusted cert, downgrade attempts)
  are first-class tests (ADR-0003).
- Channel binding and `require_auth` give deployments real downgrade protection.
