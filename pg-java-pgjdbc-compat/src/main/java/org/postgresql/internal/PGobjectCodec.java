package org.postgresql.internal;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.codec.Codec;
import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.sql.SQLException;
import org.postgresql.util.PGobject;

/**
 * A codec that maps one PostgreSQL type OID onto an {@link PGobject} subclass (interval, the geometric
 * types, money, ...), so the compat layer's {@code getObject} returns the {@code org.postgresql.*} shape
 * pgjdbc clients expect. It decodes the server's text value through the subclass's {@code (String)}
 * constructor and binds it back through {@link PGobject#getValue()}. Registered over the built-in codecs
 * via {@code CoreConnection.registerCodecOverriding} at connect time (before any query runs).
 *
 * @param <T> the {@code org.postgresql.*} value type
 */
final class PGobjectCodec<T extends PGobject> implements Codec<T> {

    /** Builds a value of type {@code T} from the server's text representation. */
    interface Factory<T> {
        T create(String text) throws SQLException;
    }

    private final Class<T> javaType;
    private final int oid;
    private final Factory<T> factory;

    PGobjectCodec(Class<T> javaType, int oid, Factory<T> factory) {
        this.javaType = javaType;
        this.oid = oid;
        this.factory = factory;
    }

    @Override
    public Class<T> javaType() {
        return javaType;
    }

    @Override
    public int[] oids() {
        return new int[] {oid};
    }

    @Override
    public T decode(ByteSlice value, int formatCode, CodecContext context) {
        // These types prefer text (preferredFormat defaults to text), so the value arrives as its text
        // form and the subclass's (String) constructor parses it -- exactly as pgjdbc builds them.
        String text = context.decode(value.array(), value.offset(), value.length());
        try {
            return factory.create(text);
        } catch (SQLException e) {
            throw new PgException("cannot decode " + javaType.getSimpleName() + " from '" + text + "'", e);
        }
    }

    @Override
    public byte[] encodeText(T value, CodecContext context) {
        String text = value.getValue();
        return text == null ? new byte[0] : text.getBytes(context.encoding());
    }
}
