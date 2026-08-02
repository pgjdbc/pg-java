# Micro-benchmark bytes/op reference (run 001)

**Superseded by [run 002](micro-bytes-per-op-002.md)**, which is the tracked reference. Kept as
the first committed capture.

Per-operation heap allocation (`gc.alloc.rate.norm`, **bytes/op**) for the driver's server-free
hot paths, from the JMH micro-harness (`pg-java-bench-jmh`, N5.1). This is the tracked allocation
KPI for the write-side work (N5.7): unlike throughput, **allocation is counted, not sampled**, so
these numbers are deterministic and machine-independent -- the same JVM produces the same bytes/op
on any host, which is why this reference can be captured on a shared box where ns/op would be too
noisy to trust.

- **Commit:** `7acf9e6` (after the P1/P2/P4 codec allocation work).
- **Method:** `java -jar pg-java-bench-jmh.jar -prof gc -f 1 -wi 3 -i 5 -w 1s -r 1s`, JVM 21,
  compiler blackholes on. Reproduce with the same command; regenerate this file when the codec or
  framing paths change and treat any unexplained increase as a regression.
- **ns/op is deliberately omitted.** On a shared host the timing error bars swamp the signal (a
  +/-9 ns error on a 13 ns decode); the deterministic bytes/op is what we gate on. Capture ns/op only
  on a quiet, pinned machine (see the module README's async-profiler runbook).

## Bytes/op

| benchmark | B/op |
| --- | --: |
| `ArrayCodecBenchmark.decodeBinary [size=1000]` | 18,048.1 |
| `ArrayCodecBenchmark.decodeBinary [size=10]` | 136.0 |
| `ArrayCodecBenchmark.decodeText [size=1000]` | 84,888.5 |
| `ArrayCodecBenchmark.decodeText [size=10]` | 728.0 |
| `ArrayCodecBenchmark.encodeBinary [size=1000]` | 72.2 |
| `ArrayCodecBenchmark.encodeBinary [size=10]` | 40.0 |
| `ArrayCodecBenchmark.encodeText [size=1000]` | 0.3 |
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
| `ScalarDecodeBenchmark.float8Binary` | 24.0 |
| `ScalarDecodeBenchmark.int4Binary` | 16.0 |
| `ScalarDecodeBenchmark.int8Binary` | 24.0 |
| `ScalarDecodeBenchmark.numericBinary` | 104.0 |
| `ScalarDecodeBenchmark.numericText` | 136.0 |
| `ScalarDecodeBenchmark.text` | 88.0 |
| `ScalarDecodeBenchmark.timestampText` | 144.0 |
| `ScalarEncodeBenchmark.float8Binary` | 0.0 |
| `ScalarEncodeBenchmark.int4Binary` | 0.0 |
| `ScalarEncodeBenchmark.int8Binary` | 0.0 |
| `ScalarEncodeBenchmark.numericText` | 144.0 |
| `ScalarEncodeBenchmark.text` | 64.0 |
| `ScalarEncodeBenchmark.timestampText` | 416.0 |

## Reading the numbers

- **Binary paths are the floor.** Scalar binary *encode* is 0 B/op (write-through into the reused
  buffer); binary *decode* allocates only the boxed result (16-24 B). The frame reader/writer are
  0 B/op. These are already optimal and are the baseline everything else is measured against.
- **The recent wins (vs the pre-optimization run).** `ArrayCodecBenchmark.encodeText [1000]`
  113,736 -> **0.3** and `intervalEncodeText` 1,680 -> **0** (write-through encoders, P1a/P2);
  `decodeText [1000]` 152,944 -> **84,888** (byte-level array parser, P1b).
- **`decodeText [1000]` residual (~85 KB).** The array byte-parser no longer allocates per element;
  the remaining cost is the per-element `String` each *scalar* element codec's `decodeText`
  materializes (`AbstractCodec.asText`). Cutting that needs a byte-level `decodeText` on the scalar
  codecs -- the next allocation target.
- **numeric/uuid still show text-encode numbers here** (`numericText` 144, `uuidEncodeText` 112)
  because those benchmarks call the codec's text path directly. P4 changed the *format the
  parameter binder chooses* (numeric/uuid now bind binary), which lives in `ParameterEncoder` and
  is not exercised by these codec-level benchmarks; its benefit is validated by the live round-trip
  tests instead.
- **Remaining text-encode allocators** worth a future pass: `byteaEncodeHexText` (288, the hex
  string round-trip) and `text` encode (64). The temporal text-encode path (`timestampText` 416)
  is **not** on the parameter-bind path -- temporals bind binary -- so it is intentionally left
  alone (see the N5.7 notes).
