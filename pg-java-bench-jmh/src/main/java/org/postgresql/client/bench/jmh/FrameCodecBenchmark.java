package org.postgresql.client.bench.jmh;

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
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * The sans-I/O framing hot path: reading a block of typed frames out of the incremental
 * {@link FrameReader}, and writing one framed message through {@link FrameWriter}. The reader block
 * is {@code rows} DataRow-shaped frames (a small payload each); the reader drains fully per
 * invocation, so it returns to empty and is reused without re-allocation.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class FrameCodecBenchmark {

    private static final byte DATA_ROW = 'D';
    private static final byte BIND = 'B';

    @Param({"1", "100"})
    private int rows;

    private final FrameReader reader = new FrameReader();
    private final FrameWriter writer = new FrameWriter();
    private byte[] frameBlock;

    @Setup(Level.Trial)
    public void setUp() {
        // A block of `rows` DataRow frames: 1 column of an 8-byte value each. Built once with a
        // throwaway writer; the read benchmark re-feeds this same block per invocation.
        FrameWriter build = new FrameWriter();
        for (int i = 0; i < rows; i++) {
            build.beginMessage(DATA_ROW);
            PgWriteBuffer body = build.buffer();
            body.writeShort(1); // column count
            body.writeInt(8); // value length
            body.writeInt(0x0badf00d);
            body.writeInt(i);
            build.endMessage();
        }
        frameBlock = build.toByteArray();
    }

    @Benchmark
    public void readFrames(Blackhole bh) {
        reader.feed(frameBlock);
        Frame frame;
        while ((frame = reader.nextTypedFrameReused()) != null) {
            bh.consume(frame.payloadLength());
        }
    }

    @Benchmark
    public void writeBindMessage(Blackhole bh) {
        // A Bind-shaped message: portal + statement C-strings, one text parameter, one result
        // format. Reused writer, reset per invocation, so buffer growth is amortized.
        writer.reset();
        writer.beginMessage(BIND);
        PgWriteBuffer body = writer.buffer();
        body.writeCString(""); // portal
        body.writeCString(""); // prepared statement
        body.writeShort(0); // parameter format count (all text)
        body.writeShort(1); // parameter count
        body.writeInt(5); // value length
        body.writeBytes(new byte[] {'h', 'e', 'l', 'l', 'o'});
        body.writeShort(1); // result format count
        body.writeShort(1); // binary
        writer.endMessage();
        bh.consume(writer.buffer().length());
    }
}
