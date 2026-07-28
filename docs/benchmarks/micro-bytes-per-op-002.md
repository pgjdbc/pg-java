# Micro-benchmark bytes/op reference (run 002)

Per-operation heap allocation (`gc.alloc.rate.norm`, **bytes/op**) for the driver's server-free
hot paths, from the JMH micro-harness (`postgresql-client-bench-jmh`, N5.1). This is the tracked
allocation KPI for the write-side work (N5.7): unlike throughput, **allocation is counted, not
sampled**, so these numbers are deterministic and machine-independent -- the same JVM produces the
same bytes/op on any host, which is why this reference can be captured on a shared box where ns/op
would be too noisy to trust.

Supersedes run 001. What changed: the scalar decode matrix now covers **both wire formats for every
type it measures** (N5.5), where run 001 could only measure binary for the integer types and text
for the rest.

- **Commit:** `0ec0783`.
- **Method:** `java -jar postgresql-client-bench-jmh.jar -prof gc -f 1 -wi 3 -i 5 -w 1s -r 1s`,
  JVM 21, compiler blackholes on. Reproduce with the same command; regenerate this file when the
  codec or framing paths change and treat any unexplained increase as a regression.
- **ns/op is deliberately omitted.** On a shared host the timing error bars swamp the signal; the
  deterministic bytes/op is what we gate on. Capture ns/op only on a quiet, pinned machine (see the
  module README's async-profiler runbook).

## Binary vs text decode (N5.5)

The reason the matrix was completed: the binary fast path had no number attached to it. Each pair
below decodes to the same value -- the benchmark verifies that at trial setup, and the check caught
a wrong constant while it was being written -- so the difference is format and nothing else.

| type | text B/op | binary B/op | binary saves |
| --- | --: | --: | --: |
| int4 | 72 | 16 | 4.5x |
| int8 | 88 | 24 | 3.7x |
| float8 | 160 | 24 | 6.7x |
| uuid | 112 | 32 | 3.5x |
| date | 80 | 24 | 3.3x |
| timestamp | 144 | 96 | 1.5x |
| numeric | 136 | 104 | 1.3x |

Binary is cheaper for every type, but the spread is the useful part. The fixed-width scalars
(int4/int8/float8/uuid/date) collapse to 16-32 bytes -- essentially just the boxed result, with the
parse gone entirely. `numeric` and `timestamp` keep most of their cost in both formats because both
build a `BigDecimal` / `LocalDateTime` whatever the input looked like. That says where further
read-side work would pay (the object construction, not the parse) and, equally, where it would not.

## Bytes/op

| benchmark | B/op |
| --- | --: |
| `ArrayCodecBenchmark.decodeBinary [size=1000]` | 18,048.1 |
| `ArrayCodecBenchmark.decodeBinary [size=10]` | 136.0 |
| `ArrayCodecBenchmark.decodeText [size=1000]` | 84,888.4 |
| `ArrayCodecBenchmark.decodeText [size=10]` | 728.0 |
| `ArrayCodecBenchmark.encodeBinary [size=1000]` | 72.2 |
| `ArrayCodecBenchmark.encodeBinary [size=10]` | 40.0 |
| `ArrayCodecBenchmark.encodeText [size=1000]` | 0.2 |
| `ArrayCodecBenchmark.encodeText [size=10]` | 0.0 |
| `FrameCodecBenchmark.readFrames [rows=100]` | 0.0 |
| `FrameCodecBenchmark.readFrames [rows=1]` | 0.0 |
| `FrameCodecBenchmark.writeBindMessage [rows=100]` | 0.0 |
| `FrameCodecBenchmark.writeBindMessage [rows=1]` | 0.0 |
| `MiscCodecBenchmark.byteaDecodeBinary` | 48.0 |
| `MiscCodecBenchmark.byteaDecodeHexText` | 160.0 |
| `MiscCodecBenchmark.byteaEncodeHexText` | 288.0 |
| `MiscCodecBenchmark.intervalDecodeText` | 488.0 |
| `MiscCodecBenchmark.intervalEncodeText` | 0.0 |
| `MiscCodecBenchmark.uuidDecodeBinary` | 32.0 |
| `MiscCodecBenchmark.uuidDecodeText` | 112.0 |
| `MiscCodecBenchmark.uuidEncodeText` | 112.0 |
| `ScalarDecodeBenchmark.dateBinary` | 24.0 |
| `ScalarDecodeBenchmark.dateText` | 80.0 |
| `ScalarDecodeBenchmark.float8Binary` | 24.0 |
| `ScalarDecodeBenchmark.float8Text` | 160.0 |
| `ScalarDecodeBenchmark.int4Binary` | 16.0 |
| `ScalarDecodeBenchmark.int4Text` | 72.0 |
| `ScalarDecodeBenchmark.int8Binary` | 24.0 |
| `ScalarDecodeBenchmark.int8Text` | 88.0 |
| `ScalarDecodeBenchmark.numericBinary` | 104.0 |
| `ScalarDecodeBenchmark.numericText` | 136.0 |
| `ScalarDecodeBenchmark.text` | 88.0 |
| `ScalarDecodeBenchmark.timestampBinary` | 96.0 |
| `ScalarDecodeBenchmark.timestampText` | 144.0 |
| `ScalarDecodeBenchmark.uuidBinary` | 32.0 |
| `ScalarDecodeBenchmark.uuidText` | 112.0 |
| `ScalarEncodeBenchmark.float8Binary` | 0.0 |
| `ScalarEncodeBenchmark.int4Binary` | 0.0 |
| `ScalarEncodeBenchmark.int8Binary` | 0.0 |
| `ScalarEncodeBenchmark.numericText` | 144.0 |
| `ScalarEncodeBenchmark.text` | 64.0 |
| `ScalarEncodeBenchmark.timestampText` | 416.0 |

## Reading the numbers

- **Binary paths are the floor.** Scalar binary *encode* is 0 B/op (write-through into the reused
  buffer); binary *decode* allocates only the boxed result (16-32 B for the fixed-width types). The
  frame reader/writer are 0 B/op. These are already optimal and are the baseline everything else is
  measured against.
- **Text decode pays for the parse**, which is why it is 3-7x binary on the fixed-width types.
- **Arrays scale with element count**, as they must: the per-element decode dominates, and the text
  form is ~4.7x the binary one at 1000 elements.
- **What is not covered here**: the per-execute parameter-bind resolution, which is package-private
  and so out of reach of this harness. `docs/follow-up.md` records the measured cost, why a
  hand-rolled probe cannot resolve it, and the two ways to bring it in.
