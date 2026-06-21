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
}
