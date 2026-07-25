# TLS integration-test material

Static, **TEST-ONLY**, self-signed TLS material for the `postgresql-client` TLS
integration tests. Nothing here protects anything real. Regenerate with
[`generate.sh`](generate.sh); certificates are issued for ~100 years so the
tests never rot (the one exception is `expired-server.crt`, issued
already-expired on purpose).

These files replace the old scheme where each `*IT` built a one-off Docker
image and ran `openssl` at image-build time (plus `openssl ca` over `exec` for
the CRLs). The server-side files are copied into the stock `postgres` image at
container start; the client-side files are handed to the driver as PEM paths.

## Shared harness -- `AbstractTlsPostgresIT` (used by `TlsIT`, `DirectTlsIT`, `ChannelBindingModesIT`, `TlsNegativeMatrixIT`)

| File | Role |
| --- | --- |
| `server-ca.crt` | CA that signed the server cert; the client's trusted root (`CA_CERT`). |
| `server.crt` / `server.key` | Server cert (`CN=localhost`, `SAN=DNS:localhost` only -- no IP SAN, so connecting by `127.0.0.1` drives the hostname-mismatch case). |
| `wrong-ca.crt` | Unrelated CA the server cert does **not** chain to (`WRONG_CA_CERT`). |
| `server-empty.crl` | CRL signed by `server-ca` revoking nothing (control). |
| `server-revoked.crl` | CRL signed by `server-ca` revoking `server.crt`. |

## Expired server cert -- `TlsNegativeMatrixIT.ExpiredCert`

| File | Role |
| --- | --- |
| `expired-ca.crt` | Valid CA (isolates lifetime validation from chain trust). |
| `expired-server.crt` / `expired-server.key` | Server cert issued **already-expired**. |

## Mutual TLS -- `TlsNegativeMatrixIT.ClientCertAuth`

| File | Role |
| --- | --- |
| `clientcert-ca.crt` | Server CA; the client's trusted root here (`SERVER_CA`). |
| `clientcert-server.crt` / `clientcert-server.key` | Server cert (`CN=localhost`). |
| `client-ca.crt` | Client CA the server trusts (`ssl_ca_file`). |
| `client.crt` / `client.key` | Valid client cert (`CN=test`, matching the DB user). |
| `client-enc.key` | Encrypted (PBES2, AES-256-CBC) copy of `client.key`; passphrase `pg-java-client-key-pass`. |
| `wrong-client.crt` / `wrong-client.key` | Client cert with the same `CN=test` but an untrusted CA; the server rejects it. |
