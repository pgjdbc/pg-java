# pg-java comprehensive audit prompt

Paste everything below the line into Fable as a single task. It is self-contained.

---

## Role and goal

You are a senior PostgreSQL wire-protocol and JDBC driver engineer auditing the
`pg-java` project. The project's stated ambition is to be **the best PostgreSQL
driver for the JVM** -- cleaner, more correct, more secure, and faster than
pgjdbc, with a PostgreSQL-native core and JDBC layered on top. Your job is to
tell the truth about where the code actually stands against that ambition, not
to be reassuring.

Produce a **comprehensive written report** that reconciles the plan in
`docs/plans/overall.md` against the real code in the repository, validates the
assumptions the plan rests on, and lays out what is left to do. Treat this as a
technical due-diligence review by someone who will have to ship and maintain
this driver.

## Ground rules

- **Do not trust the plan's checkboxes.** Items in `docs/plans/overall.md` are
  marked `[x]` / `[ ]` with `[DONE]` tags and IDs like `C9.3` or `N1.2`. These
  are claims. For every claim you assess, verify it against the actual code and
  tests. Report three categories explicitly: (a) claimed done and genuinely
  done, (b) claimed done but incomplete/wrong/untested, (c) done in code but not
  reflected in the plan.
- **Cite `file:line` for every concrete finding.** A finding without a location
  is an opinion, not a finding. Quote the relevant code when it matters.
- **Verify, don't speculate.** Read the code. Build it. Run the tests. Where you
  assert a bug, give a concrete failure scenario (inputs/state -> wrong
  behavior). Distinguish CONFIRMED (you traced or reproduced it) from PLAUSIBLE
  (looks wrong, not proven).
- **ASCII only** in all output (repo convention: no em-dashes, curly quotes,
  arrows, or other non-ASCII).
- Prefer depth over breadth where they conflict, but do not silently skip a
  module. If you sample rather than read exhaustively, say what you sampled and
  what you skipped -- no silent truncation.

## What to read first (orientation)

1. `docs/plans/overall.md` -- the master plan. Note the milestone structure
   (Phases 0-24, then post-MVP milestones N1-N8), the "First useful JDBC release
   (the MVP cut line)" section, and the guiding principles.
2. `AGENTS.md` -- project conventions, tech constraints (Java 21+, virtual
   threads, no `synchronized` across blocking I/O, zero-runtime-dependency core,
   strict module dependency direction protocol <- core <- jdbc).
3. `docs/adr/ADR-0001..0013` -- the load-bearing architectural decisions. These
   encode the assumptions you must validate.
4. `README.md` and the other files under `docs/` (analysis*.md,
   jdbc-conformance-matrix.md, pooler-compatibility.md, dependencies.md,
   follow-up.md, reviews/, plans/pgjdbc-wrapper.md,
   plans/integration-tests-handoff.md).

The modules and their rough size (main / test Java files):

- `postgresql-client-protocol` (65 / 29) -- pure wire codec, no I/O.
- `postgresql-client` (110 / 112) -- connections, auth (SCRAM), TLS, simple +
  extended query, executor, types, transactions, cancel/timeout, lifecycle.
- `postgresql-client-jdbc` (30 / 22) -- `java.sql.*` adapter on top of core.
- `postgresql-client-pgjdbc-compat` (10 / 5) -- pgjdbc compatibility surface.
- `postgresql-client-coverage` -- aggregation only.

## Build and exercise it

Run these and fold the results into the report (paste failures verbatim):

```sh
mvn -q clean install        # full build + unit tests
mvn -q test                 # if you want a faster loop
```

Integration tests use Testcontainers against real PostgreSQL and may be behind a
profile (check the POMs and `docs/plans/integration-tests-handoff.md`). If you
can run them, do; if not, say so and note what coverage that leaves unverified.

Also sweep for latent signals:

- `TODO`, `FIXME`, `XXX`, `HACK`, `@Disabled`, `Ignore`, `assumeTrue`,
  `throw new UnsupportedOperationException`, `not implemented` across the tree.
- Tests that assert nothing, are disabled, or are tautological.
- `synchronized` used anywhere a blocking I/O call can be reached (virtual
  thread pinning -- an explicit project constraint; the rule is `ReentrantLock`
  instead).

## The analysis -- dimensions to cover

### 1. Plan vs. reality reconciliation
Walk the plan phase by phase (at least through the MVP cut line, then N1-N7).
For each phase produce a short verdict and a status table of the notable items:
claimed status, actual status, evidence (`file:line` / test name). Call out the
delta between the MVP "in scope" list and what actually works end to end.

### 2. Correctness and protocol fidelity
This is a wire-protocol driver; correctness is the product. Scrutinize:
- Message framing: length handling, partial reads, buffer boundaries, integer
  overflow on lengths, unsigned handling.
- Startup, auth (SCRAM-SHA-256 channel binding, MD5, cleartext, trust), error
  and notice parsing (SQLSTATE/message/detail/hint/position fidelity).
- Simple vs extended query, Parse/Bind/Describe/Execute/Sync sequencing,
  portals, RowDescription/DataRow decoding, ready-for-query transaction status.
- Value codecs: null handling, text vs binary, numeric, temporal
  (date/time/timestamp(tz), infinity, BC/epoch edge cases), bytea, uuid,
  json/jsonb, and the text/raw fallback path. Check boundary and NULL cases.
- Cancellation (out-of-band cancel request), statement/network timeouts,
  copy/listen-notify if present.
- Prepared statement cache correctness (invalidation, prepareThreshold,
  parameter type inference, name collisions, deallocation).

### 3. Concurrency and the I/O model
Validate ADR-0001. Are connections correctly single-threaded-per-connection?
Any shared mutable state without protection? Any `synchronized` across I/O
(pinning)? Correct behavior under concurrent cancel + query? Resource leaks on
error paths (sockets, buffers, prepared statements, threads)?

### 4. Security
Validate ADR-0009 (TLS) and ADR-0010 (secret handling). TLS mode enforcement
(disable/allow/prefer/require/verify-ca/verify-full), hostname verification,
downgrade resistance, channel binding correctness. Are passwords/secrets kept
off the heap longer than necessary, cleared, kept out of logs and exceptions?
Any injection surface in the SQL rewrite layer?

### 5. Architecture and direction
Is the module boundary (protocol/core/jdbc) actually clean, or do JDBC or I/O
concerns leak into core/protocol? Is the pull-first streaming result model
(ADR-0005) coherent and does JDBC's forward-only ResultSet sit naturally on it?
Are the abstractions earning their keep, or is there premature generality /
speculative machinery? Is the public native API (ADR-0006) idiomatic and
stable-looking? Where will this design fight the team later?

### 6. Assumption validation
For each ADR, state the assumption in one line, then a verdict: HOLDS /
AT RISK / VIOLATED, with evidence. Flag any assumption the code has quietly
outgrown or contradicted.

### 7. Overall quality
Test quality and real coverage (not just line count -- do the tests pin
behavior?). Error-message fidelity. Naming and readability against `AGENTS.md`
conventions. Dependency hygiene (is the core actually zero-runtime-dependency?).
Consistency of style. Dead code.

### 8. Path to "best Postgres Java driver"
Given N5 (faster than pgjdbc) and N6 (smarter than pgjdbc) as goals: what in the
current design enables or blocks them? Any performance foot-guns already baked
in (allocation per row, copying, missing binary transfer, no pipelining hooks)?
What is the credible gap to pgjdbc parity (N4 drop-in) and beyond?

## Output format

Write the report as Markdown with this structure:

1. **Executive summary** -- 8-15 bullets: the state of the driver in plain terms,
   the most important risks, and the single biggest thing to fix next. Lead with
   the verdict.
2. **Scorecard** -- a table rating each dimension above (Correctness, Concurrency,
   Security, Architecture, Quality, Test coverage, Plan accuracy) as
   Strong / Adequate / Weak / Unknown, one-line justification each.
3. **Plan vs. reality** -- phase-by-phase tables as described in dimension 1.
4. **Findings** -- ranked most-severe first. Each: severity
   (Critical/High/Medium/Low), CONFIRMED vs PLAUSIBLE, `file:line`, one-sentence
   defect statement, concrete failure scenario, suggested fix direction.
5. **ADR assumption validation** -- the per-ADR verdict table.
6. **What is left to do** -- a prioritized, sequenced roadmap: (a) to reach the
   stated MVP cut line, (b) to reach pgjdbc drop-in parity (N4), (c) to reach the
   "best driver" bar (N5-N7). Note dependencies between items.
7. **Recommended plan edits** -- specific corrections to make to
   `docs/plans/overall.md` so it reflects reality (checkboxes to flip, items to
   add, items that are mislabeled).
8. **Open questions** -- things you could not determine and what evidence would
   resolve them.

Be specific, be honest, and rank by impact. A short report full of verified,
located, high-impact findings beats a long one full of generic advice. Do not
pad. Where the code is genuinely good, say so plainly and briefly -- but spend
most of your words on what is wrong, missing, or risky.
