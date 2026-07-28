# Security-default decisions left open by the 2026-07 audit

Four findings from [repo-audit-2026-07.md](repo-audit-2026-07.md) are not
mechanical fixes: each changes what an *unconfigured* connection does, so each
is a product decision about who breaks. This is the brief for making them.

All four are now decided and implemented; the reasoning is kept with each, and
ADR-0009 and ADR-0011 carry the amendments. Nothing in the 2026-07 audit is
open.

## H-1: the default `sslmode` -- DECIDED (gate the credential)

Implemented in `6a06215` (core), `2d67cd0` (compat parity), tests `aa9ca2d`;
ADR-0009 amended. Measured cost, from running the integration matrix rather
than estimating: pre-14 servers default to md5 storage, so all of them need
`allowUnencryptedPasswordAuth=true`, as does PgBouncer; 14+ with SCRAM is
untouched. The reasoning that led here:


**Today:** `PgConnectionConfig` defaults to `PREFER`. TLS is attempted, any
certificate is accepted (`TlsContexts` uses a trust-all manager below
`verify-ca`), and a server that declines TLS gets a plaintext reconnect.
`require_auth` is unset, so a cleartext password or MD5 digest will cross that
plaintext channel if the server asks for one. ADR-0009 blessed this as libpq
parity after an earlier review flagged it.

The audit's H-2 (fixed, `d9f08c2`) removed the worst part of this: a failure
*after* the credential was sent no longer triggers a plaintext retry that
resends it. What remains is the posture itself.

**What the alternatives cost:**

| option | what breaks |
| --- | --- |
| Keep `prefer` | Nothing. The gap stays: an unconfigured connection is MITM-able, and the driver's "most secure" goal stays aspirational. |
| Default `verify-full` | Every connection to a server with a self-signed or private-CA certificate, which is the default for most PostgreSQL installations, and every connection to a server without TLS at all. This is not a tail case; it is the common case. It also cannot be fixed by the application without either a truststore or an explicit downgrade, so the migration cost lands on every user at once. |
| Default `require` | Servers without TLS break; certificate problems do not, because nothing is validated. Encrypts everything, authenticates nothing -- so it stops passive capture but not an active MITM, which is the threat that matters here. Cheaper than `verify-full`, and a smaller security gain than it looks. |
| Keep `prefer`, gate the *credential* | Nothing breaks for TLS or trust-store reasons. What breaks is exactly the deployments that send a cleartext password or MD5 digest over an unencrypted TCP connection -- which is the disclosure the audit is really about. Already scoped in `docs/follow-up.md` as **N2.9**, which defers it pending this decision. SCRAM over plaintext is unaffected (no password crosses the wire), so a modern server with `scram-sha-256` keeps working untouched. |

**The fourth option is the one worth costing out first.** It targets the actual
disclosure rather than the transport, its blast radius is the set of
deployments that are demonstrably leaking credentials today, and the driver
already warns at exactly that moment (N2.12), so the population that would break
is observable in logs before anything is changed. Unix sockets are already
exempt.

If the default *is* flipped, ADR-0009 needs amending in the same series (it
currently blesses `prefer`), along with `docs/pooler-compatibility.md` and the
compat matrix, and `TlsNegativeMatrixIT` is the integration test that moves.

## M-2: `PG*` environment variables read by default -- DECIDED (per-layer switch)

Implemented in `f4acbdf` (core) and `8bc697a` (compat): one
`ignoreEnvironment` property that drops the environment wholesale, off in core
and on in the compat driver. Better than the per-variable allowlist below,
because the set of `PG*` variables grows and an allowlist has to be maintained
to stay correct, and because it lets the *layer* decide -- which is where the
difference actually lives, since pgjdbc reads no environment at all.

What it does not do: a core or native-JDBC user still inherits the environment
by default. They now have a switch; they do not have a safe default. That is
the same libpq-parity question as H-1 and should be settled with it.

The reasoning that led here:


**Today:** `ConnectionStringParser` merges `PGHOST`, `PGPORT`, `PGUSER`,
`PGDATABASE`, `PGPASSWORD`, `PGSSLMODE`, `PGSSLROOTCERT`, `PGCHANNELBINDING`,
`PGREQUIREAUTH` and more as defaults. The audit's point is the downgrade
surface: `PGSSLMODE=disable` in an environment the application does not control
silently weakens every connection that does not name `sslmode` itself.

M-1 (fixed, `aeb5b42`) closed the worst instance -- the environment could
override an *explicit* `ssl=true`. The environment is now strictly a default.

**Options:** all-or-nothing opt-in (the audit's suggestion) costs migrants the
libpq behavior they came for. The narrower cut is to keep the *addressing*
variables (`PGHOST`, `PGPORT`, `PGUSER`, `PGDATABASE`, `PGAPPNAME`) and drop
the *security-policy* ones (`PGSSLMODE`, `PGSSLROOTCERT`, `PGCHANNELBINDING`,
`PGREQUIREAUTH`) unless opted in: a stray environment variable can then
misdirect a connection, but it cannot silently weaken one. `PGPASSWORD` is its
own question, and is tied to the `PgPassFile` decision below.

## M-3: revocation checking -- DECIDED (opt-in `sslcrl`, off by default)

Implemented in `22ccc1d`. The rest of this section is the reasoning that led
there.


**Today:** `SslMaterials` builds its trust manager from the platform trust store
with no CRL or OCSP checking, so a revoked server certificate still validates
under `verify-ca`/`verify-full`.

**Options:** enabling OCSP by default makes every connection depend on a
responder being reachable, and the failure mode (soft-fail) provides little
assurance while the alternative (hard-fail) turns a responder outage into an
outage. libpq's answer is explicit `sslcrl`/`sslcrldir` parameters. Matching
that -- opt-in CRL, documented, off by default -- is the low-risk move and is
what a deployment that needs revocation actually wants (its own CRL, not a
public responder).

## `PgPassFile` / `PgServiceFile` -- DECIDED (wire up, opt-in, off by default)

`PgPassFile` implemented in `b6d2020`: `passfile=<path>` or `usepassfile=true`
enables it, and nothing is read otherwise -- `PGPASSFILE` locates the file but
cannot enable it. `PgServiceFile` still needs the same wiring; `service=<name>`
makes it opt-in by construction. The rest of this section is the reasoning.


**Today:** both are fully implemented and tested, with zero call sites. A
migrant from libpq who relies on `~/.pgpass` silently gets no password, and
falls back to `PGPASSWORD` -- an environment variable that leaks through
`/proc`, process listings and CI logs, which is the less safe of the two.

**Options:** wiring them up is libpq parity and improves the credential story
(this is the audit's framing). It needs the permission check libpq performs --
refuse a `.pgpass` that is group- or world-readable -- and a decision about
whether reading a file in `$HOME` by default is acceptable for a library, which
is the same class of question as M-2. Deleting them is the honest alternative if
the answer is no; leaving them is the one option that helps nobody.
