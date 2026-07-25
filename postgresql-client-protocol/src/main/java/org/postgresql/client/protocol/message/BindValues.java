package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * The parameter values of a {@code Bind}, written straight into the wire buffer. This lets the core
 * encode each value directly into the outbound buffer (write-through) instead of first materializing
 * a {@code byte[]} per parameter and a {@code byte[][]} holder (task 6c); the {@link #ofByteArrays}
 * adapter keeps the pre-encoded {@code byte[][]} form for callers (and the batch path) that still
 * build the bytes up front.
 *
 * <p>{@link #writeValue} writes the value in the exact {@code Bind} wire form: {@code -1} as a 4-byte
 * length for SQL NULL, otherwise a 4-byte length followed by that many value bytes.
 */
public interface BindValues {

    /** The number of parameter values. */
    int count();

    /** Writes value {@code index} (length-prefixed, {@code -1} for SQL NULL) into {@code buf}. */
    void writeValue(int index, PgWriteBuffer buf);

    /** A {@link BindValues} over a pre-encoded {@code byte[][]} (a {@code null} element is SQL NULL). */
    static BindValues ofByteArrays(byte[][] values) {
        return new ByteArrayBindValues(values);
    }

    /** The {@link #ofByteArrays} implementation: writes each pre-encoded value length-prefixed. */
    record ByteArrayBindValues(byte[][] values) implements BindValues {
        @Override
        public int count() {
            return values.length;
        }

        @Override
        public void writeValue(int index, PgWriteBuffer buf) {
            byte[] value = values[index];
            if (value == null) {
                buf.writeInt(-1);
            } else {
                buf.writeInt(value.length);
                buf.writeBytes(value);
            }
        }
    }
}
