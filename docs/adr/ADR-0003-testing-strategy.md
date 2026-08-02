# ADR-0003: Testing strategy

Status: Accepted

## Context

A wire-protocol driver is easy to make "pass its own tests" while still being
wrong, because the same reasoning that wrote an encoder can write a test that
agrees with it. Correctness needs ground truth and adversarial inputs, and
protocol behavior needs a real server without forcing Docker on every build.

## Decision

A layered test strategy combining unit tests, ground-truth fixtures, a mock
server, and a gated integration matrix.

- Unit tests (JUnit 5) in each module; protocol/orchestration tests use in-memory
  transports and golden fixtures that are independent of the encoder (not
  hand-derived from the same reasoning that wrote it). The shipped fixtures are
  spec-derived, built by hand from the message-format documentation; a
  capture-based libpq/Wireshark/psql corpus is the stronger ground truth and
  remains aspirational (N7.3).
- A programmable mock PostgreSQL server (test-only) drives auth edge cases,
  protocol-version negotiation, protocol violations, and server-closes-mid-query.
- Integration tests use Testcontainers plus a PostgreSQL image via the Failsafe
  plugin in a dedicated profile (a normal `mvn test` does not require Docker).
- A negative TLS matrix is first-class: `verify-full` rejects hostname mismatch;
  expired/untrusted certs fail closed; `channelBinding=require` refuses a
  downgrade.
- Differential testing vs libpq/pgjdbc: identical queries, diff values/types.
- A PostgreSQL version matrix in CI: currently 18, 17, 16, 15, 14, plus optional
  dev/beta (19). Includes at least one PgBouncer transaction-pooling job.
- Decoders get fuzz/property tests (plain JUnit plus a seeded RNG, no dedicated
  property-testing dependency); a load test asserts no virtual-thread pinning.

## Consequences

- Fast feedback by default: plain `mvn test` is unit-only and Docker-free;
  integration tests run under the `integration-tests` profile and in CI.
- Golden fixtures and the mock server are first-class test assets that later
  phases extend (the wire-compatibility corpus, C2.14) rather than reinventing.
- The negative TLS and pooler jobs make security and proxy behavior regressions
  visible.
