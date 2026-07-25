# ADR-0001: I/O and concurrency model

Status: Accepted (amended 2026-07-25; see Amendments)

## Context

A PostgreSQL driver must choose an I/O and concurrency model up front because it
shapes every layer above it. The realistic options are an async/reactive event
loop (e.g. Netty/NIO), a pure sans-I/O protocol state machine (h11/hyper style),
or blocking code on ordinary threads. Java 21 virtual threads change the trade-off:
blocking code no longer costs a platform thread per connection.

## Decision

Codecs-only sans-I/O plus a pluggable blocking transport. No Netty, no NIO event
loop, virtual-thread friendly, and no async/reactive API.

- The codecs (framing, message encode/decode) are sans-I/O and pure in
  `postgresql-client-protocol`. They never touch a socket and are unit-testable without a
  server.
- The orchestration (auth handshake, query lifecycle, extended-protocol
  sequencing, async-message handling) is ordinary blocking code in `postgresql-client`
  driven by a `Transport`. It is not a pure state machine, though it explicitly
  tracks protocol state.
- Virtual-thread friendly, not virtual-thread powered. In normal use the caller's
  thread blocks in driver calls; on Java 21+ that thread may be virtual and the
  driver must not pin it. Discipline, required throughout: never hold a
  `synchronized` monitor across a blocking I/O call (use `ReentrantLock`); avoid
  thread-locals for per-call state on hot paths. A CI test asserts non-pinning
  (`-Djdk.tracePinnedThreads`).
- No async/reactive API. A non-blocking API would be a second code path for no
  real benefit here. Were it ever reconsidered, only the byte-level codecs would
  carry over; the blocking orchestration would need an async rewrite.
- We are explicitly not building a full sans-I/O protocol state machine: it
  imposes an awkward internal API and is the biggest design risk for a
  blocking-first driver.

## Consequences

- One code path to build, test, and maintain.
- Scaling honesty: virtual threads remove client-side thread cost; they do not
  remove per-connection socket/buffer memory, and they do nothing about
  server-side connection limits and per-session cost, which are the real ceiling
  on connection counts. We claim "threads are not the client-side bottleneck,"
  not unlimited connections.
- Non-pinning discipline (`ReentrantLock`, no thread-locals on hot paths) is a
  hard rule, enforced by a CI pinning test.
- Reconsidering async later means an orchestration rewrite; the codecs are
  reusable.

## Amendments

- **How the non-pinning rule is actually enforced (2026-07-25).** The decision
  above says "A CI test asserts non-pinning (`-Djdk.tracePinnedThreads`)". That
  described neither the test nor a mechanism that still exists, and the gap let a
  real violation through (compat catalog lookups holding a monitor across a
  network round trip). What is true:
  - `-Djdk.tracePinnedThreads` was deprecated in Java 22 and **removed in Java
    24**; it was never what the test used.
  - `VirtualThreadPinningIT` records the JFR `jdk.VirtualThreadPinned` event
    under virtual-thread load and fails on any pin whose stack enters driver
    code. It is an integration test (needs Docker), it only proves the workload
    it drives, and since **JEP 491 (Java 24) `synchronized` no longer pins at
    all**, so on a current JDK it cannot fail for the reason it was written.
  - The rule is therefore carried primarily by a *static* gate,
    `NoSynchronizedSourcePolicyTest`: no shipped module may use `synchronized`
    at all. Banning the keyword outright, rather than judging which monitors
    span I/O today, is deliberate - that judgement does not survive a later edit
    inside the guarded block. Exceptions are allowlisted in the test with their
    reason (currently only `PgDriver`'s `DriverManager` registration, which
    touches no I/O). The gate runs in a plain `mvn test`, on every JDK.

  The rule itself is unchanged. Only the claim about its enforcement is
  corrected.
