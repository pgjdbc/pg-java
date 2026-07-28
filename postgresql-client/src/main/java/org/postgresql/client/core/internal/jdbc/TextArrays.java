package org.postgresql.client.core.internal.jdbc;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Oids;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.UserTypeCodecs;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

/**
 * Decodes a PostgreSQL array literal ({@code {1,2,3}}) using the registered array codec for its type
 * OID, so a caller that holds a literal rather than a live result column can still get the elements.
 *
 * <p>This exists because the codecs decode from a {@link ByteSlice}, which lives in the protocol
 * module the jdbc and compat layers must not reach directly (ADR-0002). Every ordinary read arrives
 * already decoded through {@code Row}; the callers here are the two that do not. The compat
 * {@code PgArray(BaseConnection, int, String)} constructor is handed a literal by ported code, and
 * {@code ResultSet.getArray} falls back to a literal when the array's element type has no codec.
 * Both go through the parser that decodes the wire form rather than a second one written alongside
 * it, which would be the same rules maintained twice.
 */
public final class TextArrays {

    private TextArrays() {}

    /**
     * The elements of {@code literal} as text, for an array type the driver has no codec for: a
     * user-defined element type, or one whose codec was never registered. The elements come back as
     * Strings because there is nothing to decode them with, which is still better than reporting the
     * whole array as a single opaque value.
     *
     * @param delimiter the element separator from {@code pg_type.typdelim}; ',' for every built-in
     *     type except {@code box}, which uses ';'
     */
    public static List<?> decodeAsText(CodecRegistry codecs, CodecContext context, String literal, char delimiter) {
        Codec<?> text = Objects.requireNonNull(codecs.forOid(Oids.TEXT), "the text codec is always registered");
        Codec<?> array = UserTypeCodecs.arrayCodec(Oids.TEXT_ARRAY, text);
        return UserTypeCodecs.decodeArrayText(array, literal, context, delimiter);
    }

    /**
     * The elements of {@code literal} decoded through the array codec registered for {@code arrayOid},
     * or {@code null} when no codec is registered for that OID (the caller falls back to reporting
     * the literal as-is) or when the codec yields something other than a list.
     *
     * @param literal the array's text form, exactly as the server would have sent it
     */
    public static @Nullable List<?> decode(CodecRegistry codecs, CodecContext context, int arrayOid, String literal) {
        Codec<?> codec = codecs.forOid(arrayOid);
        if (codec == null) {
            return null;
        }
        byte[] bytes = literal.getBytes(context.encoding());
        Object decoded = codec.decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
        return decoded instanceof List<?> list ? list : null;
    }
}
