package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.codec.Codec;
import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.core.codec.CodecRegistry;
import java.util.List;

/**
 * Encodes query parameters for the extended protocol's {@code Bind} (ADR-0011, ADR-0012). Each
 * value is encoded to its text-format wire bytes via the registered {@link Codec} for its Java
 * type, with the declared type OID following the parameter-typing policy: an untyped NULL and a
 * value with no registered codec are sent as the unspecified OID for server inference, and a
 * String follows the configured {@link StringType}.
 *
 * <p>All parameters are sent in text format for now (an empty Bind parameter-format array means
 * "all text"); binary parameter encoding is a later refinement.
 */
final class ParameterEncoder {

    private ParameterEncoder() {}

    /** The encoded parameters: declared type OIDs and text-format value bytes (null = SQL NULL). */
    record Encoded(int[] typeOids, int[] parameterFormatCodes, byte[][] values) {}

    static Encoded encode(
            List<Object> parameters, CodecRegistry registry, CodecContext context, StringType stringType) {
        int count = parameters.size();
        int[] typeOids = new int[count];
        byte[][] values = new byte[count][];
        for (int i = 0; i < count; i++) {
            Object parameter = parameters.get(i);
            if (parameter == null) {
                typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
                values[i] = null;
            } else if (parameter instanceof String string) {
                typeOids[i] = ParameterTyping.stringParameterOid(stringType);
                values[i] = string.getBytes(context.encoding());
            } else if (parameter instanceof PgRange<?> range) {
                encodeRange(registry, context, range, i, typeOids, values);
            } else if (parameter instanceof PgMultirange<?> multirange) {
                encodeMultirange(registry, context, multirange, i, typeOids, values);
            } else {
                encodeWithCodec(registry, context, parameter, i, typeOids, values);
            }
        }
        // An empty parameter-format array means "all text".
        return new Encoded(typeOids, new int[0], values);
    }

    @SuppressWarnings("unchecked")
    private static void encodeWithCodec(
            CodecRegistry registry, CodecContext context, Object parameter, int i, int[] typeOids, byte[][] values) {
        Codec<Object> codec = (Codec<Object>) registry.forType(parameter.getClass());
        if (codec != null) {
            int[] oids = codec.oids();
            typeOids[i] = oids.length > 0 ? oids[0] : ParameterTyping.UNTYPED_NULL_OID;
            values[i] = codec.encodeText(parameter, context);
        } else {
            // No codec: send the value's text form and let the server infer the type.
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            values[i] = parameter.toString().getBytes(context.encoding());
        }
    }

    /**
     * Encodes a range. The element type is erased, so the range codec (and thus the range OID) is
     * resolved from the runtime class of a bound value. When no bound is available (an empty or
     * fully unbounded range) or no range codec matches the element type, the range is sent with the
     * unspecified OID and its text form for the server to infer from context.
     */
    @SuppressWarnings("unchecked")
    private static void encodeRange(
            CodecRegistry registry, CodecContext context, PgRange<?> range, int i, int[] typeOids, byte[][] values) {
        Class<?> elementType = boundType(range);
        Codec<Object> codec = elementType == null ? null : (Codec<Object>) registry.rangeForElementType(elementType);
        if (codec != null) {
            typeOids[i] = codec.oids()[0];
            values[i] = codec.encodeText(range, context);
        } else {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            values[i] = range.toString().getBytes(context.encoding());
        }
    }

    @SuppressWarnings("unchecked")
    private static void encodeMultirange(
            CodecRegistry registry,
            CodecContext context,
            PgMultirange<?> multirange,
            int i,
            int[] typeOids,
            byte[][] values) {
        Class<?> elementType = null;
        for (PgRange<?> range : multirange.ranges()) {
            elementType = boundType(range);
            if (elementType != null) {
                break;
            }
        }
        Codec<Object> codec =
                elementType == null ? null : (Codec<Object>) registry.multirangeForElementType(elementType);
        if (codec != null) {
            typeOids[i] = codec.oids()[0];
            values[i] = codec.encodeText(multirange, context);
        } else {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            values[i] = multirangeText(multirange).getBytes(context.encoding());
        }
    }

    /** The runtime class of a range's lower or upper bound, or {@code null} if neither is present. */
    private static Class<?> boundType(PgRange<?> range) {
        if (range.lower() != null) {
            return range.lower().getClass();
        }
        return range.upper() == null ? null : range.upper().getClass();
    }

    /** A best-effort multirange literal ({@code {r1,r2}}) for the server-inference fallback. */
    private static String multirangeText(PgMultirange<?> multirange) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (PgRange<?> range : multirange.ranges()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(range);
        }
        return sb.append('}').toString();
    }
}
