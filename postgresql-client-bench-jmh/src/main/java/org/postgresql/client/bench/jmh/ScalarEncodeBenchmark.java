package org.postgresql.client.bench.jmh;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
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
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * Encode CPU for the scalar codecs: each benchmark encodes one bound value into a reused
 * {@link PgWriteBuffer} (reset per invocation, so buffer growth is amortized and the number is the
 * per-parameter encode CPU the Bind path pays). Binary where the codec prefers it (int/float),
 * text for the string-form types (numeric/text/timestamp).
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class ScalarEncodeBenchmark {

    private CodecContext context;
    private final PgWriteBuffer buffer = new PgWriteBuffer(256);

    private Codec<Object> int4;
    private Codec<Object> int8;
    private Codec<Object> float8;
    private Codec<Object> numeric;
    private Codec<Object> text;
    private Codec<Object> timestamp;

    private Integer intValue;
    private Long longValue;
    private Double doubleValue;
    private BigDecimal numericValue;
    private String textValue;
    private LocalDateTime timestampValue;

    @SuppressWarnings("unchecked")
    private static Codec<Object> forOid(CodecRegistry registry, int oid) {
        return (Codec<Object>) registry.forOid(oid);
    }

    @Setup(Level.Trial)
    public void setUp() {
        context = CodecContext.defaults();
        CodecRegistry registry = Codecs.defaultRegistry();
        int4 = forOid(registry, Oids.INT4);
        int8 = forOid(registry, Oids.INT8);
        float8 = forOid(registry, Oids.FLOAT8);
        numeric = forOid(registry, Oids.NUMERIC);
        text = forOid(registry, Oids.TEXT);
        timestamp = forOid(registry, Oids.TIMESTAMP);

        intValue = 0x12345678;
        longValue = 0x0123456789abcdefL;
        doubleValue = 3.141592653589793;
        numericValue = new BigDecimal("12345.6789");
        textValue = "the quick brown fox jumps over the lazy dog";
        timestampValue = LocalDateTime.of(2026, 7, 23, 14, 25, 48, 130_861_000);
    }

    private void encodeBinary(Codec<Object> codec, Object value, Blackhole bh) {
        buffer.reset();
        codec.encodeBinaryTo(buffer, value, context);
        bh.consume(buffer.length());
    }

    private void encodeText(Codec<Object> codec, Object value, Blackhole bh) {
        buffer.reset();
        codec.encodeTextTo(buffer, value, context);
        bh.consume(buffer.length());
    }

    @Benchmark
    public void int4Binary(Blackhole bh) {
        encodeBinary(int4, intValue, bh);
    }

    @Benchmark
    public void int8Binary(Blackhole bh) {
        encodeBinary(int8, longValue, bh);
    }

    @Benchmark
    public void float8Binary(Blackhole bh) {
        encodeBinary(float8, doubleValue, bh);
    }

    @Benchmark
    public void numericText(Blackhole bh) {
        encodeText(numeric, numericValue, bh);
    }

    @Benchmark
    public void text(Blackhole bh) {
        encodeText(text, textValue, bh);
    }

    @Benchmark
    public void timestampText(Blackhole bh) {
        encodeText(timestamp, timestampValue, bh);
    }

    /**
     * A text-format parameter with no codec (a bound String) written straight into the buffer: the
     * length prefix is reserved, the chars go in, the prefix is back-filled. This is what the Bind
     * path does; {@link #textParameterViaByteArray} is the same value materialized as a byte[]
     * first, so the pair isolates the intermediate array.
     */
    @Benchmark
    public void textParameterWriteThrough(Blackhole bh) {
        buffer.reset();
        int lengthSlot = buffer.reserveInt();
        buffer.writeString(textValue, StandardCharsets.UTF_8);
        buffer.setInt(lengthSlot, buffer.length() - lengthSlot - 4);
        bh.consume(buffer.length());
    }

    /** The write-through pair's baseline: encode to a byte[], then length-prefix and copy it in. */
    @Benchmark
    public void textParameterViaByteArray(Blackhole bh) {
        buffer.reset();
        byte[] bytes = textValue.getBytes(StandardCharsets.UTF_8);
        buffer.writeInt(bytes.length);
        buffer.writeBytes(bytes);
        bh.consume(buffer.length());
    }
}
