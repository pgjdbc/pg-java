# Micro-benchmark bytes/op reference (run 003)

Adds the two paths the 2026-07 repo audit called out (R8, R9) to the tracked allocation KPI, with
before/after numbers for the fixes. Everything not listed here is unchanged from run 002; that file
remains the reference for the codec and framing paths.

- **Commit:** `1f7ad8d` (after `41832bd` and `f86b367`).
- **Method:** `java -jar postgresql-client-bench-jmh.jar <pattern> -prof gc -f 2 -wi 5 -i 10 -w 1s
  -r 1s`, JVM 21, compiler blackholes on. The parameter pair was also run at `-f 3` to tighten the
  ns/op error bars, since the decision hinged on them.
- **ns/op is quoted here** (run 002 deliberately omits it) because both changes had to be judged on
  CPU as well as allocation. The error bars are given with every number; on this shared box they
  are wide enough that only the row-lookup result is decisive on time.

## R8: per-column codec resolution (`CodecLookupBenchmark`)

A column read resolves its codec by type OID. `HashMap<Integer, Codec<?>>` boxed the OID and the
box escaped into `HashMap.get`, so it was a real allocation for every OID above the
`Integer.valueOf` cache -- varchar (1043), timestamp (1114), numeric (1700), and all user types.

| benchmark | before ns/op | after ns/op | before B/op | after B/op |
| --- | --: | --: | --: | --: |
| `lookupCachedBoxOid` (int4, OID 23) | 4.125 +- 0.385 | 3.039 +- 0.413 | ~0 | ~0 |
| `lookupUncachedBoxOid` (varchar, OID 1043) | 6.907 +- 1.406 | 3.051 +- 0.206 | 16.0 | ~0 |
| `lookupRowOfFiveColumns` | 25.800 +- 2.651 | 8.776 +- 0.567 | 48.0 | ~0 |

The five-column row is the shape that matters: 2.9x faster with the allocation gone, both well
outside the error bars. The 48 B/op is exactly three boxes, one for each of the three OIDs in that
row above 127, which is what confirmed the diagnosis before the fix was written.

## R9: a text parameter's bind value (`ScalarEncodeBenchmark.textParameter*`)

A bound `String` was encoded to a `byte[]` at resolve time and copied into the outbound buffer at
bind time. The pair below encodes the same 43-character ASCII value into the same buffer, one
through `writeString`, one through `getBytes` plus a copy, so the difference is the intermediate
array and nothing else.

| benchmark | ns/op | B/op |
| --- | --: | --: |
| `textParameterViaByteArray` (the old path) | 31.532 +- 4.915 | 64.0 |
| `textParameterWriteThrough` (the new path) | 35.674 +- 4.131 | ~0 |

Read this honestly: the allocation is gone, and the ns/op difference is inside the error bars. It
is not a CPU win and is not claimed as one. A first attempt at the ASCII fast path branched per
character and measured 52.6 +- 4.7 ns/op -- a real regression; accumulating a mask and testing it
once at the end is what brought it back to parity, and that negative result is recorded here so the
branchy form is not tried again.

## Reading the numbers

- **Allocation remains the gate.** Both fixes are justified by the deterministic B/op column; the
  ns/op column is reported because a fix that halves allocation while doubling CPU is not a fix,
  and it took a measurement to know which of these two was which.
- **The parameter-bind resolution above the buffer is still not directly measurable** from this
  harness (`ParameterEncoder` is package-private); `docs/follow-up.md` records that gap. The
  `textParameter*` pair measures the buffer-level mechanism the fix turns on, not the whole
  resolve-plus-bind path.
