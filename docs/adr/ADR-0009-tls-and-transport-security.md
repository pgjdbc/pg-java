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

## Amendments

- **The credential is gated on encryption; the transport default is unchanged
  (2026-07-28, audit H-1).** This ADR blessed `sslmode=prefer` as libpq parity
  after an earlier review flagged it as AT RISK. The default stands, but the
  conclusion it rested on -- that the alternative was flipping the transport --
  was too narrow. `verify-full` by default breaks every server with a
  self-signed or private-CA certificate, which is most PostgreSQL installations,
  and a default that everyone must override is one they will override with
  `sslmode=disable`: strictly worse than `prefer`.

  What the finding is actually about is the credential, so that is what is
  gated. When the server requests `password` or `md5` over a TCP connection with
  no TLS, the driver refuses before the credential is disclosed
  (`StandardAuthenticator.guardPlaintextDisclosure`). SCRAM is unaffected, since
  no password crosses the wire; Unix sockets are exempt; `sslmode` is untouched.
  This closes the N2.9 follow-up, which deferred exactly this pending the
  decision.

  The check cannot live in `sslmode`, and that is the point: the server -- or an
  active interceptor answering in its place -- chooses the authentication
  method, so the disclosure has to be judged where it happens rather than from
  the transport policy the client set.

  Cost, measured against the integration matrix rather than estimated:
  PostgreSQL's `password_encryption` defaulted to `md5` until 14, so every
  pre-14 server using password authentication needs the opt-out
  (`allowUnencryptedPasswordAuth=true`), as does PgBouncer, which authenticates
  with md5 over a plaintext socket. Servers on 14+ with `scram-sha-256` see no
  change at all.

- **The pgjdbc compat layer keeps pgjdbc's posture (2026-07-28).** Defaults are a
  property of the layer, not of the driver. `postgresql-client-pgjdbc-compat`
  sets `allowUnencryptedPasswordAuth=true` and `ignoreEnvironment=true` on every
  connection, because pgjdbc sends the credential whenever the server asks and
  reads no `PG*` environment at all. A drop-in whose security behavior differs
  from the driver it replaces changes what an application does on a jar swap,
  which is the one thing it must not do; the native driver is where the stricter
  default belongs.
