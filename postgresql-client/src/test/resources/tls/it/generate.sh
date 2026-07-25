#!/bin/bash
# Regenerates the static TLS material used by the postgresql-client TLS integration
# tests (AbstractTlsPostgresIT / TlsNegativeMatrixIT). Everything here is
# TEST-ONLY, self-signed, and protects nothing.
#
#   ./generate.sh
#
# The script writes the curated set of certs/keys/CRLs straight into this
# directory (overwriting the checked-in copies) and prunes every intermediate
# it produced (CSRs, extension files, serial files, and the CA private keys --
# no runtime signing happens, so those are never needed). Certificates are
# issued for ~100 years so the tests never rot; the sole exception is
# expired-server.crt, issued already-expired on purpose (that IS the test).
#
# See README.md for what each file is and which test consumes it.
set -eux

cd "$(dirname "$0")"

DAYS=36500  # ~100 years
SAN=$'subjectAltName=DNS:localhost\nbasicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth'
CLIENT_KEY_PASS='pg-java-client-key-pass'

# ---------------------------------------------------------------------------
# Shared harness (AbstractTlsPostgresIT): a CA, a server cert (CN=localhost,
# SAN=DNS:localhost only -- no IP SAN, so 127.0.0.1 drives hostname mismatch),
# and an unrelated "wrong" CA the server cert does not chain to.
# ---------------------------------------------------------------------------
openssl req -new -x509 -nodes -newkey rsa:2048 -days "$DAYS" \
  -keyout server-ca.key -out server-ca.crt -subj '/CN=pg-java-test-ca'
openssl req -new -nodes -newkey rsa:2048 \
  -keyout server.key -out server.csr -subj '/CN=localhost'
printf '%s\n' "$SAN" > server.ext
openssl x509 -req -in server.csr -CA server-ca.crt -CAkey server-ca.key \
  -CAcreateserial -days "$DAYS" -out server.crt -extfile server.ext
openssl req -new -x509 -nodes -newkey rsa:2048 -days "$DAYS" \
  -keyout wrong-ca.key -out wrong-ca.crt -subj '/CN=pg-java-wrong-ca'

# CRLs signed by the shared harness CA: one empty (control) and one revoking the
# server cert. nextUpdate is 100 years out so the CRLs never expire either.
mkdir -p crldb
printf '[ca]\ndefault_ca = pgjava\n[pgjava]\ndatabase = ./crldb/index.txt\ncrlnumber = ./crldb/crlnumber\ndefault_md = sha256\ndefault_crl_days = %s\n' "$DAYS" > crldb/ca.cnf
: > crldb/index.txt
: > crldb/index.txt.attr
echo 01 > crldb/crlnumber
openssl ca -config crldb/ca.cnf -cert server-ca.crt -keyfile server-ca.key -gencrl -out server-empty.crl
openssl ca -config crldb/ca.cnf -cert server-ca.crt -keyfile server-ca.key -revoke server.crt
openssl ca -config crldb/ca.cnf -cert server-ca.crt -keyfile server-ca.key -gencrl -out server-revoked.crl

# ---------------------------------------------------------------------------
# Expired server cert: a valid CA but a server cert issued already-expired
# (-days -1 puts notAfter a day before generation, so it stays expired forever).
# ---------------------------------------------------------------------------
openssl req -new -x509 -nodes -newkey rsa:2048 -days "$DAYS" \
  -keyout expired-ca.key -out expired-ca.crt -subj '/CN=pg-java-expired-it-ca'
openssl req -new -nodes -newkey rsa:2048 \
  -keyout expired-server.key -out expired-server.csr -subj '/CN=localhost'
printf '%s\n' "$SAN" > expired-server.ext
openssl x509 -req -in expired-server.csr -CA expired-ca.crt -CAkey expired-ca.key \
  -CAcreateserial -days -1 -out expired-server.crt -extfile expired-server.ext

# ---------------------------------------------------------------------------
# Mutual-TLS (client certificates): server CA + cert, a client CA, a valid
# client cert (CN=test, matching the DB user), an encrypted copy of the client
# key, and a "wrong" client cert (same CN, unrelated CA) the server rejects.
# ---------------------------------------------------------------------------
openssl req -new -x509 -nodes -newkey rsa:2048 -days "$DAYS" \
  -keyout clientcert-ca.key -out clientcert-ca.crt -subj '/CN=pg-java-clientcert-it-ca'
openssl req -new -nodes -newkey rsa:2048 \
  -keyout clientcert-server.key -out clientcert-server.csr -subj '/CN=localhost'
printf '%s\n' "$SAN" > clientcert-server.ext
openssl x509 -req -in clientcert-server.csr -CA clientcert-ca.crt -CAkey clientcert-ca.key \
  -CAcreateserial -days "$DAYS" -out clientcert-server.crt -extfile clientcert-server.ext

openssl req -new -x509 -nodes -newkey rsa:2048 -days "$DAYS" \
  -keyout client-ca.key -out client-ca.crt -subj '/CN=pg-java-client-ca'
openssl req -new -nodes -newkey rsa:2048 \
  -keyout client.key -out client.csr -subj '/CN=test'
openssl x509 -req -in client.csr -CA client-ca.crt -CAkey client-ca.key \
  -CAcreateserial -days "$DAYS" -out client.crt
openssl pkcs8 -topk8 -v2 aes-256-cbc -in client.key -out client-enc.key \
  -passout pass:"$CLIENT_KEY_PASS"

openssl req -new -x509 -nodes -newkey rsa:2048 -days "$DAYS" \
  -keyout wrong-client-ca.key -out wrong-client-ca.crt -subj '/CN=pg-java-wrong-client-ca'
openssl req -new -nodes -newkey rsa:2048 \
  -keyout wrong-client.key -out wrong-client.csr -subj '/CN=test'
openssl x509 -req -in wrong-client.csr -CA wrong-client-ca.crt -CAkey wrong-client-ca.key \
  -CAcreateserial -days "$DAYS" -out wrong-client.crt

# ---------------------------------------------------------------------------
# Prune every intermediate: CSRs, extension files, serial files, the CRL
# working database, and all CA private keys (nothing signs at runtime).
# ---------------------------------------------------------------------------
rm -rf crldb
rm -f -- *.csr *.ext *.srl \
  server-ca.key wrong-ca.key expired-ca.key clientcert-ca.key \
  client-ca.key wrong-client-ca.key wrong-client-ca.crt

echo "OK: regenerated TLS integration-test material in $(pwd)"
