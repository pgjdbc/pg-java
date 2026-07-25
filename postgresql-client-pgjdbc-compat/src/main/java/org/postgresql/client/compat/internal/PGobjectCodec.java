package org.postgresql.client.compat.internal;

import java.sql.SQLException;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.codec.AbstractCodec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.util.PGobject;

/**
 * A codec that maps one PostgreSQL type OID onto an {@link PGobject} subclass (interval, the geometric
 * types, money, ...), so the compat layer's {@code getObject} returns the {@code org.postgresql.*} shape
 * pgjdbc clients expect. It decodes the server's text value through the subclass's {@code (String)}
 * constructor and binds it back through {@link PGobject#getValue()}. Extends {@link AbstractCodec} so it
 * works in text terms only -- the base class owns the wire {@code ByteSlice} decode, keeping the compat
 * module off the protocol layer (ADR-0002). Registered over the built-in codecs via
 * {@code CoreConnection.registerCodecOverriding} at connect time (before any query runs).
 *
 * @param <T> the {@code org.postgresql.*} value type
 */
final class PGobjectCodec<T extends PGobject> extends AbstractCodec<T> {

    /** Builds a value of type {@code T} from the server's text representation. */
    interface Factory<T> {
        T create(String text) throws SQLException;
    }

    private final Factory<T> factory;

    PGobjectCodec(Class<T> javaType, int oid, Factory<T> factory) {
        super(javaType, oid);
        this.factory = factory;
    }

    @Override
    protected T decodeText(String text, CodecContext context) {
        // These types prefer text (the default), so the value arrives as its text form and the subclass's
        // (String) constructor parses it -- exactly as pgjdbc builds them.
        try {
            return factory.create(text);
        } catch (SQLException e) {
            throw new PgException("cannot decode " + javaType().getSimpleName() + " from '" + text + "'", e);
        }
    }

    @Override
    protected String encodeAsText(T value, CodecContext context) {
        String text = value.getValue();
        return text == null ? "" : text;
    }
}
