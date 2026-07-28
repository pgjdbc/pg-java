# Plan: driver performance (pipelining, allocation, binary decode)

Status: **largely executed, and superseded as a tracker.** The pipelining, write-through
encode, and binary-decode work landed under N5.x; the numbers that justified each step
are in `docs/benchmarks/`. Kept as the design record for why each item was chosen and
what it was measured against. Its checkboxes were not maintained as the work landed --
[`overall.md`](overall.md) is the live list -- so an unticked box here means "see
overall.md", not "not done".


Turns the benchmark findings (`docs/benchmarks/pgjava-vs-pgjdbc-00{1,2}.md`) into a concrete,
measure-first work plan. At that starting point the macro bench established: pg-java was at
parity (within ~1-7%) on single-round-trip paths and COPY, but

- **~11x slower on default (non-rewritten) batches** -- `executeBatch` was one round-trip per
  row while pgjdbc pipelines. (Since closed by the N5.2 pipelined batch work; run 013 has
  batches at parity or better.)
- **3-7x more heap allocated per op** on point queries and single-row writes
  (~2.9-4.4 KB/op vs pgjdbc's 0.5-0.9 KB). (Since closed by the N5.7 allocation work;
  runs 007+ and `micro-bytes-per-op-002.md` track the current numbers.)

So the two headline levers were **pipelining** (bulk throughput) and **allocation** (GC
pressure and, secondarily, point-query latency). A third contributing lever is **binary
decode**, and the whole effort is gated on a **measurement harness**. These map onto existing
milestones N5.1 (measure), N5.2 (pipelining), N5.5 (binary), N5.7 (allocation).

## 1. Guiding principles (measure-first)

- **Quantify every change before merge.** Two independent signals:
  - **bytes/op from the macro bench is DETERMINISTIC** (allocation is not noisy). It is the
    primary KPI for the allocation work -- we can watch it fall toward pgjdbc's numbers.
  - **JMH micro-benchmarks** for per-call CPU/latency: the macro bench has ~3-5% run-to-run
    noise that swamps a single decode/encode optimization, so per-call wins need JMH.
  - **async-profiler** alloc + cpu flame graphs to attribute bytes/cycles to exact sites.
- **One lever at a time; re-bench; commit the number.** Each optimization is its own commit
  with a before/after figure in the message or the tracking report.
- **No behavior change on the wire.** Binary decode must round-trip-match the text path;
  pipelining must preserve `BatchUpdateException` and error semantics. Keep the ASCII, spotless,
  and coverage gates green.
- **Stay virtual-thread friendly (ADR-0001).** No async/threads added on the hot path;
  pipelining is a single-threaded interleave.

## 2. Enabler FIRST: measurement harness (N5.1)

Do this before optimizing -- without it we cannot attribute a 3% macro delta, and bytes/op
gives an immediate deterministic score for the allocation work.

- [ ] JMH micro-benchmark module (or profile) with benches for the hottest per-call paths:
      decode int/long/text/numeric/timestamp per value; parameter encode/bind per param; the
      Parse/Bind/Execute exchange against a loopback or mock server; row materialization.
- [ ] async-profiler runbook (alloc + cpu) checked into `docs/benchmarks/` so anyone can
      reproduce a flame graph for a workload.
- [ ] A tracked results file that records bytes/op and ops/sec per workload per change, so the
      trend is visible (the macro `postgresql-client-bench` already emits both; wire it into a committed
      report per milestone -- run 003, 004, ...).
- [ ] (Nice) an EpsilonGC / fixed-heap bench mode to isolate allocation-driven differences and
      report GC time.

## 3. Pillar A -- Pipelining (N5.2): the batch gap

The biggest single user-visible win. Bulk `executeBatch` is the most common real-world bulk
path and we are 10.9x behind by default.

### Problem (grounded in code)

Every exchange is a full round-trip: `CoreConnection.execute` (`CoreConnection.java:192`)
`requireIdle()`, sends `Parse/Bind/Describe/Execute/Sync`, sets `busy=true`, and a synchronous
loop reads to `ReadyForQuery`. `WireChannel.send` (`WireChannel.java:35`) flushes on every
call. `PgPreparedStatement.executeLargeBatch` loops `execute()` per row -> N * round-trip.
The array-rewrite reaches parity but only for single-row INSERTs; a batched UPDATE/DELETE or a
declined INSERT still pays N round-trips.

### Design

- **New core primitive** `executeBatchPipelined(CorePreparedStatement stmt, <param sets>) ->
  long[] counts`:
  - Prepare (name) the statement once; only Bind + Execute repeat.
  - **Chunked pipelining with a bounded in-flight window**: send W (Bind, Execute) pairs, then
    drain their responses, repeat, with a trailing Sync per chunk. N rows -> ceil(N/W)
    round-trips instead of N.
  - **Bound W by estimated BYTES (request + response), not just a count.** This is the critical
    correctness detail: if we write all messages before reading, the server's responses can
    fill the socket receive buffer while we are still writing and both directions deadlock. A
    byte budget (e.g. ~64 KB pending) sized from the row width avoids it. Wide rows must be in
    the deadlock stress test.
  - **Single-threaded interleave** (write a window, read a window) -- no async, no extra
    threads; fits the blocking/virtual-thread model.
  - **Error boundary**: after an `ErrorResponse` the backend skips messages to the next Sync.
    Report `BatchUpdateException` with the update counts of items before the failure, mark the
    rest `EXECUTE_FAILED`, drain to `ReadyForQuery`, keep the connection usable.
- **JDBC wiring**: `PgPreparedStatement.executeLargeBatch` uses the pipelined primitive for the
  non-rewritten path (and the array-rewrite stays as a further INSERT optimization). Preserve
  generated-keys (RETURNING) batches and `BatchUpdateException` semantics.
- **Shared with the native pipelining API (N6.4)** -- same core primitive. Landed as the
  package-private `PipelinedExchange` engine (ADR-0019): `executeBatch` (the batch facade,
  8 MiB row-free budget) and the public `PgPipeline` (64 KiB budget, row-returning statements)
  are two facades over it.

### Sub-steps (each: commit + mock/IT test + bench)

- [ ] A1. Core: a send that buffers without flushing (or a multi-message batch send), so many
      Bind/Execute can be queued before one flush. (`WireChannel.send` flushes per call today.)
- [ ] A2. Core: `executeBatchPipelined` with a small fixed window (correctness first); mock-server
      test pinning the message sequence and the error boundary.
- [ ] A3. Core: byte-budget window sizing; a deadlock stress IT (large batch x wide rows).
- [ ] A4. JDBC: wire `executeBatch`; preserve `BatchUpdateException`, generated keys, and the
      array-rewrite path.
- [ ] A5. Bench: batch-insert (no rewrite), batch-update, batch-delete -> confirm ~10x; commit
      the report; tick N5.2.

### Risks

Deadlock (mitigated by the byte budget + wide-row test); mid-pipeline transaction abort
semantics; interaction with fetch size and RETURNING; fall back to the per-row path on any
doubt.

## 4. Pillar B -- Allocation reduction (N5.7): the 3-7x bytes/op gap

Grounded in an allocation audit of the read/decode/bind path. P2 (CodecContext cached), P5
(encoder reuse), and P8 (O(1) column-name index) are already in place. Order the rest by
leverage (bytes/op impact x frequency); each is verified by the deterministic bytes/op KPI.

Checkbox states below were reconciled against the code on 2026-07-25; B5, B6, and B8 had
landed without being ticked, and B1 and B4 are partly done.

### Quick wins (low risk, broad, deterministic) -- do first

- [x] B5. DONE. `PgPreparedStatement.boundParameters()` used to allocate `new ArrayList<>(Arrays.asList(
      parameters))` per execute -- two objects just to hand
      params to core, which re-reads them into arrays. Pass the `Object[]` (or a `List` view).
- [x] B6. DONE via a `primaryOid()` accessor. Was `AbstractCodec.oids().clone()` per bound
      parameter, called from `ParameterEncoder.encodeWithCodec` -- a fresh `int[]` clone just to read `oids[0]`.
      Add a `firstOid()` accessor or cache the clone. (This is P10.)
- [ ] B4. PARTIAL: the common fixed tags are interned, but `tag.split(" ")` survives for
      count-bearing tags (`CommandComplete.java:118`). Was: tag parsed ~4x per write via `SimpleResultSummary.of`
      (`SimpleResultSummary.java:10-13` -> `CommandComplete.java:47` `tag.split(" ")` + boxing).
      Parse the tag once. Inflates every single-row INSERT/UPDATE/DELETE. (This is P11.)
- [ ] B3. Per-execute `int[]` rebuilds that are cacheable on `CorePreparedStatement` (metadata
      is fixed once described): `columnTypeOids` (`CoreConnection.java:419`), the result-format
      array `ResultFormatPolicy.forColumns` (`ResultFormatPolicy.java:38`), and memoize the
      `cacheKey` StringBuilder+String rebuilt every execute (`CoreConnection.java:290`, P9).
- [ ] B2. Numeric boxing: `SimpleRow.getInt/getLong` return `Integer`/`Long`
      (`SimpleRow.java:110,127`) and `PgResultSet` immediately unboxes. Add a primitive core
      accessor (`getIntOr(col, sentinel)` + `wasNull`, or an int-returning path) -- removes one
      box per numeric column on the select-by-id hot path.

### Structural (bigger, do after the harness + quick wins)

- [ ] B1. PARTIAL: `FrameReader` now holds a `reusableFrame`, but `new Frame()` remains on two
      paths (`FrameReader.java:151,157`). Was: each `DataRow` costs ~5 allocations -- `new Frame`
      (`FrameReader.java:184`), `new PgReadBuffer` (`Frame.java:43`), two `int[]` (offsets +
      lengths) and the `DataRow` record (`DataRow.java:25-26,40`). `SimpleRow` and the framing
      buffer are already reused per connection; extend the same reuse to a mutable frame
      carrier + a reusable read cursor + stream-owned offset/length arrays refilled per row.
      Touches every row of every result set -- the largest structural win.
- [ ] B7. `getObject` text path allocates ByteSlice + String + `trim()` String + box per value
      (`SimpleRow.java:147-153`, `AbstractCodec.java:64`, `ScalarCodecs.java:38`). Parse straight
      from bytes where the codec allows; largely subsumed by Pillar C (binary decode).
- [x] B8. DONE. Temporal getters no longer capture a `() -> row.getString(col)` lambda per call;
      they use a non-capturing path, as the int/string getters already did.

### Method

Rank with an async-profiler alloc flame graph per workload, knock down the top site, re-run the
macro bench and watch bytes/op fall toward pgjdbc's 0.5-0.9 KB. Each site = one commit with the
before/after bytes/op.

## 5. Pillar C -- Binary decode (N5.5): cuts CPU and allocation together

Numeric and arrays still decode via text (String + parse), which is both CPU (parse) and 4
allocations per value through `getObject` (Pillar B7). Stable scalars and fixed-width temporals
already decode binary and are requested binary on the named path.

- [ ] C1. Numeric binary decode (base-10000 digit groups) -> removes the String+trim+parse chain
      for `numeric`/`decimal`.
- [ ] C2. Array binary decode -> removes text array parsing.
- [ ] Keep text by design where documented (timestamptz/timetz/interval -- session-tz / composite
      forms). Measure via the `types` workload (bytes/op + ops/sec) and a JMH decode micro.

## 6. Anything else? (secondary levers)

- **select-by-id latency (~7%)**: expected to be mostly B2 + B3; re-measure after Pillar B
  before treating it as a separate item.
- **Virtual-thread high-concurrency**: benchmark pg-java's non-pinning advantage vs pgjdbc under
  thousands of virtual threads (`postgresql-client-bench --virtual-threads`). This is a place pg-java
  should *win* -- a differentiator to publish, not a deficit. Add a bench cell.
- **TLS throughput**: not yet benchmarked; a separate axis (encrypt/decrypt cost). Add a TLS
  bench cell before claiming TLS parity.
- **prepareThreshold default (5)**: the first 5 executes reparse; document and confirm it is not
  a steady-state gap (the `prepared` workload is already at parity).
- **COPY**: already at parity; low priority.

## 7. Sequencing and next steps

Recommended order (enabler -> broad cheap wins -> big wins -> structural/binary):

1. **Enabler (N5.1)**: stand up the JMH harness + async-profiler runbook + wire bytes/op into a
   tracked report. Everything after is measured against it.
2. **Two tracks can proceed in parallel** (different subsystems, no conflict):
   - *Track B-quick* (allocation quick wins B5, B6, B4, B3, B2): low risk, improve EVERY
     workload, deterministic bytes/op verification, build momentum.
   - *Track A* (pipelining N5.2): the biggest single win; self-contained in the batch executor.
3. **Then**: B1 (per-row read-loop reuse) -- the largest structural allocation win, once the
   harness and quick wins are in.
4. **Then**: Pillar C (numeric/array binary decode) -- after B, since binary decode changes the
   decode path B7 touches.
5. After each pillar, re-run the macro bench (run 003, 004, ...), commit the report, and tick the
   matching milestone (N5.1/N5.2/N5.5/N5.7). The N5 exit criterion -- a committed report showing
   parity-or-better on every measured path -- is met when the batch gap is closed and bytes/op
   is at or below pgjdbc across the suite.

### Immediate next step

Land the measurement enabler (step 1), then start Track A (pipelining) and Track B-quick in
parallel. Pipelining is the headline number; the allocation quick wins are the fastest,
lowest-risk improvements and touch every workload.
