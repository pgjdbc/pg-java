# pg-java JMH micro-benchmarks (N5.1)

Per-call CPU micro-benchmarks for the driver's **server-free hot paths**: value codecs
(decode/encode, text and binary), the sans-I/O frame reader/writer, and the write buffer.

This is the micro half of N5.1. It is distinct from [`postgresql-client-bench`](../postgresql-client-bench), the
driver-agnostic pgbench-style **macro** harness that times the driver against a live server:

| | `postgresql-client-bench` (macro) | `postgresql-client-bench-jmh` (micro, this module) |
| --- | --- | --- |
| Measures | end-to-end throughput/latency vs a real server | per-call CPU of one internal operation |
| Driver | supplied externally, reached reflectively | depends on `postgresql-client`/`postgresql-client-protocol` directly |
| Server | required (managed or external) | none |
| Noise floor | ~3-5% (network, OS, DB) | JMH-controlled; sub-ns resolution |

Use the macro harness for "is a query faster end to end"; use this when a code change should move a
specific internal path (a codec, the framer) and the macro noise would drown the signal.

## Build and run

```bash
# Build the runnable jar (from the repo root):
./mvnw -q -pl postgresql-client-bench-jmh -am package -DskipTests

# List benchmarks:
java -jar postgresql-client-bench-jmh/target/postgresql-client-bench-jmh.jar -l

# Run all of them (JMH defaults: 5 warmup + 5 measurement iterations, 1 fork):
java -jar postgresql-client-bench-jmh/target/postgresql-client-bench-jmh.jar

# Run a subset by regex, e.g. just the decode codecs:
java -jar postgresql-client-bench-jmh/target/postgresql-client-bench-jmh.jar ScalarDecodeBenchmark

# Machine-readable output for tracking (JSON/CSV):
java -jar postgresql-client-bench-jmh/target/postgresql-client-bench-jmh.jar -rf json -rff bench.json
```

Standard JMH flags apply (`-f` forks, `-wi`/`-i` iterations, `-w`/`-r` times, `-p key=val` for
`@Param`, `-prof gc` for allocation rate). Run `... -h` for the full list.

## Benchmarks

- `ScalarDecodeBenchmark` -- decode one value through the registry-resolved codec (the per-column
  row-decode call): int4/int8/float8 binary, numeric/text/timestamp text.
- `ScalarEncodeBenchmark` -- encode one bound value into a reused write buffer (the per-parameter
  Bind call): same type set, binary where the codec prefers it.
- `FrameCodecBenchmark` -- read a block of `rows` (`@Param` 1/100) DataRow frames out of the
  incremental `FrameReader`, and write one Bind-shaped message through `FrameWriter`.

## Measuring allocations (bytes/op)

The write-side allocation cluster (N5.7) is tracked in bytes/op, not just ns/op. JMH's GC profiler
reports normalized allocation rate:

```bash
java -jar postgresql-client-bench-jmh/target/postgresql-client-bench-jmh.jar ScalarEncodeBenchmark -prof gc
# gc.alloc.rate.norm is bytes allocated per operation.
```

## Profiling a hot benchmark (async-profiler runbook)

To see *why* a benchmark is slow, attach [async-profiler](https://github.com/async-profiler/async-profiler)
through JMH's `-prof async` (point `libPath` at your `libasyncProfiler.so`):

```bash
java -jar postgresql-client-bench-jmh/target/postgresql-client-bench-jmh.jar ScalarEncodeBenchmark.timestampText \
    -prof "async:libPath=/path/to/libasyncProfiler.so;output=flamegraph;dir=target/prof"
# Opens target/prof/<benchmark>/flame-cpu-forward.html -- the CPU flame graph for that path.
```

For allocation flame graphs, add `event=alloc`. Keep the JVM/OS/HW steady across a comparison
(same machine, `-f 1` minimum, no turbo/thermal drift) -- the numbers are only meaningful relative
to a baseline taken the same way.

## Notes

- Build-only and **not published** (like `postgresql-client-bench`); nothing here ships in the driver jars.
- The `BenchmarkWiringTest` runs one benchmark in-process during `mvn test` to prove the JMH
  annotation processor generated the harness -- a broken `@Benchmark` fails the build, not just a
  later manual run.
- Committed reference numbers live under [`docs/benchmarks/`](../docs/benchmarks); this box is not
  a controlled environment, so treat ad-hoc local runs as directional only.
