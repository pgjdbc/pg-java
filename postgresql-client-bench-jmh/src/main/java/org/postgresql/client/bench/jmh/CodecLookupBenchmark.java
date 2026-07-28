package org.postgresql.client.bench.jmh;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.protocol.Oids;

/** Per-column codec resolution: the map lookup every getObject/getString on a row performs. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(2)
@State(Scope.Thread)
public class CodecLookupBenchmark {

    private CodecRegistry registry;

    @Setup(Level.Trial)
    public void setUp() {
        registry = Codecs.defaultRegistry();
    }

    /** int4 = 23: inside the Integer.valueOf cache. */
    @Benchmark
    public void lookupCachedBoxOid(Blackhole bh) {
        bh.consume(registry.forOid(Oids.INT4));
    }

    /** varchar = 1043: outside the Integer.valueOf cache, so the box is a fresh object. */
    @Benchmark
    public void lookupUncachedBoxOid(Blackhole bh) {
        bh.consume(registry.forOid(Oids.VARCHAR));
    }

    /** A 5-column row's worth of lookups, the shape a result-set scan actually performs. */
    @Benchmark
    public void lookupRowOfFiveColumns(Blackhole bh) {
        bh.consume(registry.forOid(Oids.INT4));
        bh.consume(registry.forOid(Oids.VARCHAR));
        bh.consume(registry.forOid(Oids.TIMESTAMP));
        bh.consume(registry.forOid(Oids.NUMERIC));
        bh.consume(registry.forOid(Oids.TEXT));
    }
}
