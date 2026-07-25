package org.postgresql.client.bench.jmh;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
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
import org.postgresql.client.core.PgInterval;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * Common non-scalar value codecs whose text forms carry a parse cost worth isolating: {@code bytea}
 * (hex {@code \x..} text and raw binary), {@code uuid} (36-char hyphenated text and 16-byte binary),
 * and {@code interval} (the ISO-8601 text parse into {@link PgInterval}). Decode both formats where
 * both exist; encode the text form (none of these has a binary parameter encoder except via the
 * scalar-of-bytes path, which is already covered).
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class MiscCodecBenchmark {

    private CodecContext context;
    private Codec<Object> bytea;
    private Codec<Object> uuid;
    private Codec<Object> interval;

    private final ByteSlice slice = new ByteSlice(new byte[0], 0, 0);
    private final PgWriteBuffer buffer = new PgWriteBuffer(256);

    private byte[] byteaHexText;
    private byte[] byteaBinary;
    private byte[] value32;
    private byte[] uuidText;
    private byte[] uuidBinary;
    private UUID uuidValue;
    private byte[] intervalText;
    private PgInterval intervalValue;

    @SuppressWarnings("unchecked")
    @Setup(Level.Trial)
    public void setUp() {
        context = CodecContext.defaults();
        CodecRegistry registry = Codecs.defaultRegistry();
        bytea = (Codec<Object>) registry.forOid(Oids.BYTEA);
        uuid = (Codec<Object>) registry.forOid(Oids.UUID);
        interval = (Codec<Object>) registry.forOid(Oids.INTERVAL);

        value32 = new byte[32];
        StringBuilder hex = new StringBuilder("\\x");
        for (int i = 0; i < value32.length; i++) {
            value32[i] = (byte) (i * 7 + 3);
            hex.append(Character.forDigit((value32[i] >> 4) & 0xF, 16))
                    .append(Character.forDigit(value32[i] & 0xF, 16));
        }
        byteaHexText = hex.toString().getBytes(StandardCharsets.US_ASCII);
        byteaBinary = value32;

        uuidValue = UUID.fromString("a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11");
        uuidText = uuidValue.toString().getBytes(StandardCharsets.US_ASCII);
        // UUID has no binary parameter encoder; the 16-byte wire form is MSB then LSB, big-endian.
        uuidBinary = new byte[16];
        putLongBE(uuidBinary, 0, uuidValue.getMostSignificantBits());
        putLongBE(uuidBinary, 8, uuidValue.getLeastSignificantBits());
        if (!uuidValue.equals(decode(uuid, uuidBinary, ProtocolConstants.FORMAT_BINARY))) {
            throw new IllegalStateException("hand-built binary uuid did not round-trip");
        }

        // The codec reads/writes ISO-8601 (PostgreSQL accepts it under any IntervalStyle); derive
        // the value by decoding so the encode benchmark round-trips exactly.
        intervalText = "P1Y2M3DT4H5M6.789S".getBytes(StandardCharsets.US_ASCII);
        intervalValue = (PgInterval) decode(interval, intervalText, ProtocolConstants.FORMAT_TEXT);
        byte[] reEncoded = interval.encodeText(intervalValue, context);
        if (!intervalValue.equals(decode(interval, reEncoded, ProtocolConstants.FORMAT_TEXT))) {
            throw new IllegalStateException("interval does not round-trip through encode/decode");
        }
    }

    private Object decode(Codec<Object> codec, byte[] bytes, int format) {
        return codec.decode(slice.set(bytes, 0, bytes.length), format, context);
    }

    private static void putLongBE(byte[] out, int offset, long v) {
        for (int i = 0; i < 8; i++) {
            out[offset + i] = (byte) (v >>> (56 - i * 8));
        }
    }

    @Benchmark
    public void byteaDecodeHexText(Blackhole bh) {
        bh.consume(decode(bytea, byteaHexText, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void byteaDecodeBinary(Blackhole bh) {
        bh.consume(decode(bytea, byteaBinary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void byteaEncodeHexText(Blackhole bh) {
        buffer.reset();
        bytea.encodeTextTo(buffer, value32, context);
        bh.consume(buffer.length());
    }

    @Benchmark
    public void uuidDecodeText(Blackhole bh) {
        bh.consume(decode(uuid, uuidText, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void uuidDecodeBinary(Blackhole bh) {
        bh.consume(decode(uuid, uuidBinary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void uuidEncodeText(Blackhole bh) {
        buffer.reset();
        uuid.encodeTextTo(buffer, uuidValue, context);
        bh.consume(buffer.length());
    }

    @Benchmark
    public void intervalDecodeText(Blackhole bh) {
        bh.consume(decode(interval, intervalText, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void intervalEncodeText(Blackhole bh) {
        buffer.reset();
        interval.encodeTextTo(buffer, intervalValue, context);
        bh.consume(buffer.length());
    }
}
