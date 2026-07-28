package org.postgresql.client.bench.jmh;

import java.nio.charset.StandardCharsets;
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
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

/**
 * Decode CPU for the scalar codecs on both wire formats. Each benchmark decodes one value from a
 * pre-built {@link ByteSlice} through the registry-resolved codec -- the exact call the row decoder
 * makes per column -- so the number is per-value decode CPU with no I/O.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class ScalarDecodeBenchmark {

    private CodecContext context;
    private Codec<?> int4;
    private Codec<?> int8;
    private Codec<?> float8;
    private Codec<?> numeric;
    private Codec<?> text;
    private Codec<?> timestamp;
    private Codec<?> uuid;
    private Codec<?> date;

    // Reused single-instance slice re-pointed per invocation (set(...) returns this), so the
    // benchmark measures decode, not slice allocation.
    private final ByteSlice slice = new ByteSlice(new byte[0], 0, 0);

    private byte[] int4Binary;
    private byte[] int8Binary;
    private byte[] float8Binary;
    private byte[] numericText;
    private byte[] numericBinary;
    private byte[] textBytes;
    private byte[] timestampText;
    private byte[] int4Text;
    private byte[] int8Text;
    private byte[] float8Text;
    private byte[] timestampBinary;
    private byte[] uuidText;
    private byte[] uuidBinary;
    private byte[] dateText;
    private byte[] dateBinary;

    @Setup(Level.Trial)
    public void setUp() {
        context = CodecContext.defaults();
        CodecRegistry registry = Codecs.defaultRegistry();
        int4 = registry.forOid(Oids.INT4);
        int8 = registry.forOid(Oids.INT8);
        float8 = registry.forOid(Oids.FLOAT8);
        numeric = registry.forOid(Oids.NUMERIC);
        text = registry.forOid(Oids.TEXT);
        timestamp = registry.forOid(Oids.TIMESTAMP);
        uuid = registry.forOid(Oids.UUID);
        date = registry.forOid(Oids.DATE);

        int4Binary = new byte[] {0x12, 0x34, 0x56, 0x78};
        int8Binary = new byte[] {0x01, 0x23, 0x45, 0x67, (byte) 0x89, (byte) 0xab, (byte) 0xcd, (byte) 0xef};
        float8Binary = new byte[] {0x40, 0x09, 0x21, (byte) 0xfb, 0x54, 0x44, 0x2d, 0x18};
        numericText = "12345.6789".getBytes(StandardCharsets.US_ASCII);
        // Binary numeric 12345.6789: base-10000 digits [1, 2345, 6789], weight 1, sign +, dscale 4.
        // (NumericCodec has no encodeBinaryTo -- numeric parameters go as text -- so the read-side
        // binary form is built by hand here and self-verified below.)
        numericBinary = shorts(3, 1, 0x0000, 4, 1, 2345, 6789);
        textBytes = "the quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8);
        timestampText = "2026-07-23 14:25:48.130861".getBytes(StandardCharsets.US_ASCII);

        // The text counterparts of the binary values above, so each pair differs only in format.
        int4Text = "305419896".getBytes(StandardCharsets.US_ASCII);
        int8Text = "81985529216486895".getBytes(StandardCharsets.US_ASCII);
        float8Text = "3.14159265358979".getBytes(StandardCharsets.US_ASCII);
        // Binary timestamp: microseconds since 2000-01-01, matching timestampText.
        timestampBinary = int64(838131948130861L);
        uuidText = "b5b1e2b6-3f9a-4d1e-8f0c-2a7d9e4c1b30".getBytes(StandardCharsets.US_ASCII);
        uuidBinary = new byte[] {
            (byte) 0xb5,
            (byte) 0xb1,
            (byte) 0xe2,
            (byte) 0xb6,
            0x3f,
            (byte) 0x9a,
            0x4d,
            0x1e,
            (byte) 0x8f,
            0x0c,
            0x2a,
            0x7d,
            (byte) 0x9e,
            0x4c,
            0x1b,
            0x30
        };
        dateText = "2026-07-23".getBytes(StandardCharsets.US_ASCII);
        // Binary date: days since 2000-01-01.
        dateBinary = new byte[] {0x00, 0x00, 0x25, (byte) 0xe4};

        // Fail fast if the hand-built wire value is wrong -- benchmarking garbage is worse than none.
        Object decoded = decode(numeric, numericBinary, ProtocolConstants.FORMAT_BINARY);
        if (!new java.math.BigDecimal("12345.6789").equals(decoded)) {
            throw new IllegalStateException("hand-built binary numeric decoded to " + decoded);
        }
        // Each text/binary pair must decode to the same value, or the comparison is meaningless.
        requireSame(
                "int4",
                decode(int4, int4Binary, ProtocolConstants.FORMAT_BINARY),
                decode(int4, int4Text, ProtocolConstants.FORMAT_TEXT));
        requireSame(
                "int8",
                decode(int8, int8Binary, ProtocolConstants.FORMAT_BINARY),
                decode(int8, int8Text, ProtocolConstants.FORMAT_TEXT));
        requireSame(
                "timestamp",
                decode(timestamp, timestampBinary, ProtocolConstants.FORMAT_BINARY),
                decode(timestamp, timestampText, ProtocolConstants.FORMAT_TEXT));
        requireSame(
                "uuid",
                decode(uuid, uuidBinary, ProtocolConstants.FORMAT_BINARY),
                decode(uuid, uuidText, ProtocolConstants.FORMAT_TEXT));
        requireSame(
                "date",
                decode(date, dateBinary, ProtocolConstants.FORMAT_BINARY),
                decode(date, dateText, ProtocolConstants.FORMAT_TEXT));
    }

    /** Fails the trial when a hand-built binary value does not match its text twin. */
    private static void requireSame(String label, Object binary, Object text) {
        if (!binary.equals(text)) {
            throw new IllegalStateException(
                    "the " + label + " text/binary pair disagree: binary=" + binary + " text=" + text);
        }
    }

    /** Packs a big-endian int64 (the binary timestamp wire form). */
    private static byte[] int64(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) (value & 0xff);
            value >>= 8;
        }
        return out;
    }

    /** Packs big-endian int16 fields into a byte array (the numeric binary wire header + digits). */
    private static byte[] shorts(int... values) {
        byte[] out = new byte[values.length * 2];
        for (int i = 0; i < values.length; i++) {
            out[i * 2] = (byte) (values[i] >> 8);
            out[i * 2 + 1] = (byte) values[i];
        }
        return out;
    }

    private Object decode(Codec<?> codec, byte[] bytes, int format) {
        return codec.decode(slice.set(bytes, 0, bytes.length), format, context);
    }

    @Benchmark
    public void int4Binary(Blackhole bh) {
        bh.consume(decode(int4, int4Binary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void int8Binary(Blackhole bh) {
        bh.consume(decode(int8, int8Binary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void float8Binary(Blackhole bh) {
        bh.consume(decode(float8, float8Binary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void numericText(Blackhole bh) {
        bh.consume(decode(numeric, numericText, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void numericBinary(Blackhole bh) {
        bh.consume(decode(numeric, numericBinary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void text(Blackhole bh) {
        bh.consume(decode(text, textBytes, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void timestampText(Blackhole bh) {
        bh.consume(decode(timestamp, timestampText, ProtocolConstants.FORMAT_TEXT));
    }

    // -- Text counterparts, so each type's two formats can be read side by side (N5.5). --

    @Benchmark
    public void int4Text(Blackhole bh) {
        bh.consume(decode(int4, int4Text, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void int8Text(Blackhole bh) {
        bh.consume(decode(int8, int8Text, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void float8Text(Blackhole bh) {
        bh.consume(decode(float8, float8Text, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void timestampBinary(Blackhole bh) {
        bh.consume(decode(timestamp, timestampBinary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void uuidText(Blackhole bh) {
        bh.consume(decode(uuid, uuidText, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void uuidBinary(Blackhole bh) {
        bh.consume(decode(uuid, uuidBinary, ProtocolConstants.FORMAT_BINARY));
    }

    @Benchmark
    public void dateText(Blackhole bh) {
        bh.consume(decode(date, dateText, ProtocolConstants.FORMAT_TEXT));
    }

    @Benchmark
    public void dateBinary(Blackhole bh) {
        bh.consume(decode(date, dateBinary, ProtocolConstants.FORMAT_BINARY));
    }
}
