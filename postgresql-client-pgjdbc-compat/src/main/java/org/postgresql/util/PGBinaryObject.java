package org.postgresql.util;

import java.sql.SQLException;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.util.PGBinaryObject}: the interface a
 * {@link PGobject} subclass implements to be sent and read in the binary wire format rather than as
 * text.
 *
 * <p><strong>Declared for source compatibility; the pg-java compat layer does not yet call it.</strong>
 * A {@code PGobject} subclass that also implements this interface still works -- it is sent and read
 * through its text form, {@link PGobject#getValue()} and {@link PGobject#setValue(String)}, exactly
 * as one that does not implement it. The consequence is a missed optimization, not a wrong value,
 * and only for a type whose text and binary forms are both valid. A type that implements
 * <em>only</em> the binary methods and leaves {@code getValue()} unusable would not work here; it
 * would not have worked under pgjdbc's text query mode either.
 *
 * <p>Honoring it means registering a codec that uses these methods for the type's OID, which is
 * tracked in {@code docs/follow-up.md}. Until then, a custom type that needs the binary format
 * should register a core {@code Codec} on the connection instead.
 */
public interface PGBinaryObject {

    /**
     * Sets this object's value from the binary representation starting at {@code offset}.
     *
     * @throws SQLException when the bytes are not a valid value for this type
     */
    void setByteValue(byte[] value, int offset) throws SQLException;

    /** The number of bytes the binary form of this value needs. */
    int lengthInBytes();

    /**
     * Writes the binary form into {@code bytes} at {@code offset}. The array is guaranteed to have
     * at least {@link #lengthInBytes()} bytes available there.
     */
    void toBytes(byte[] bytes, int offset);
}
