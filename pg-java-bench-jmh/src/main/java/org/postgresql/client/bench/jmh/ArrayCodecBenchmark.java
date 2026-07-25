package org.postgresql.client.bench.jmh;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * The {@code int4[]} array codec on both wire formats and both directions -- the recursive
 * text-literal parser/renderer ({@code {1,2,...}} &lt;-&gt; nested {@link List}) and the binary
 * array path (element-count-prefixed values decoded/encoded through the element codec). This is the
 * aggregate multi-value hot path array-heavy workloads pay; {@code @Param size} varies the element
 * count so the per-element cost and its allocation scaling are both visible.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class ArrayCodecBenchmark {

    @Param({"10", "1000"})
    private int size;

    private CodecContext context;
    private Codec<Object> intArray;
    private final ByteSlice slice = new ByteSlice(new byte[0], 0, 0);
    private final PgWriteBuffer buffer = new PgWriteBuffer(4096);

    private List<Integer> value;
    private byte[] textBytes;
    private byte[] binaryBytes;

    @SuppressWarnings("unchecked")
    @Setup(Level.Trial)
    public void setUp() {
        context = CodecContext.defaults();
        CodecRegistry registry = Codecs.defaultRegistry();
        intArray = (Codec<Object>) registry.forOid(Oids.INT4_ARRAY);

        value = new ArrayList<>(size);
        StringBuilder text = new StringBuilder("{");
        for (int i = 0; i < size; i++) {
            value.add(i);
            if (i > 0) {
                text.append(',');
            }
            text.append(i);
        }
        text.append('}');
        textBytes = text.toString().getBytes(StandardCharsets.US_ASCII);
        binaryBytes = intArray.encodeBinary(value, context);
    }

    @Benchmark
    public void decodeText(Blackhole bh) {
        bh.consume(intArray.decode(slice.set(textBytes, 0, textBytes.length), ProtocolConstants.FORMAT_TEXT, context));
    }

    @Benchmark
    public void decodeBinary(Blackhole bh) {
        bh.consume(intArray.decode(
                slice.set(binaryBytes, 0, binaryBytes.length), ProtocolConstants.FORMAT_BINARY, context));
    }

    @Benchmark
    public void encodeText(Blackhole bh) {
        buffer.reset();
        intArray.encodeTextTo(buffer, value, context);
        bh.consume(buffer.length());
    }

    @Benchmark
    public void encodeBinary(Blackhole bh) {
        buffer.reset();
        intArray.encodeBinaryTo(buffer, value, context);
        bh.consume(buffer.length());
    }
}
