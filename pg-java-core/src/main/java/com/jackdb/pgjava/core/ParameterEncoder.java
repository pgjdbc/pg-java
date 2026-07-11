package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.codec.Codec;
import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.core.codec.CodecRegistry;
import com.jackdb.pgjava.core.codec.CompositeText;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import com.jackdb.pgjava.protocol.message.BindValues;
import java.util.List;

/**
 * Encodes query parameters for the extended protocol's {@code Bind} (ADR-0011, ADR-0012). Each
 * value is encoded to its text-format wire bytes via the registered {@link Codec} for its Java
 * type, with the declared type OID following the parameter-typing policy: an untyped NULL and a
 * value with no registered codec are sent as the unspecified OID for server inference, and a
 * String follows the configured {@link StringType}.
 *
 * <p>Each parameter's Bind format is chosen per value: a codec that {@code prefersBinaryParameter()}
 * (a stable scalar whose type OID is already declared) is sent in binary, everything else in text.
 * When no parameter is binary the format array stays the shared empty "all text" array (an empty
 * Bind parameter-format array means "all text"), so the common case allocates nothing extra.
 *
 * <p>Two shapes are produced from the same per-parameter resolution: {@link #encode} materializes a
 * {@code byte[][]} up front (the batch path needs each value's size for its byte-budget windowing),
 * while {@link #encodeDeferred} keeps the resolved codec + value and writes each straight into the
 * wire buffer at {@code Bind} time (write-through, task 6c), so a single execute allocates no
 * per-parameter {@code byte[]} for the codec-encoded values.
 */
final class ParameterEncoder {

    private ParameterEncoder() {}

    /**
     * An empty {@code int[]} shared for the "all text" parameter-format array (never mutated
     * downstream: {@code Bind} only reads it), so every execute does not allocate a fresh one.
     */
    private static final int[] NO_FORMATS = new int[0];

    private static final byte[][] NO_VALUES = new byte[0][];

    /**
     * Resolves composite (row) types by name at bind time: the row type itself for a
     * {@link PgComposite} parameter, and its array type for a {@code List} of composites. The
     * connection supplies a lenient implementation for a single execute (a miss returns {@code null}
     * and the encoder falls back to a literal under the unspecified OID) and a strict, cache-only one
     * for the batch path (a miss throws, since the pipelined send cannot query the catalog).
     */
    interface CompositeResolver {
        Codec<?> composite(String typeName);

        Codec<?> compositeArray(String typeName);
    }

    /** The encoded parameters: declared type OIDs and text-format value bytes (null = SQL NULL). */
    record Encoded(int[] typeOids, int[] parameterFormatCodes, byte[][] values) {}

    /** Shared encoding for a parameterless execute (e.g. {@code SELECT 1}); all fields are empty. */
    static final Encoded EMPTY = new Encoded(NO_FORMATS, NO_FORMATS, NO_VALUES);

    /** The write-through form: declared type OIDs plus a {@link BindValues} that encodes on demand. */
    record Deferred(int[] typeOids, int[] parameterFormatCodes, BindValues values) {}

    private static final Deferred DEFERRED_EMPTY =
            new Deferred(NO_FORMATS, NO_FORMATS, BindValues.ofByteArrays(NO_VALUES));

    /**
     * The per-parameter resolution shared by both shapes: the declared type OIDs, and for each
     * parameter either a resolved codec + raw value (encoded on demand) or a pre-encoded {@code byte[]}
     * (or {@code null} for SQL NULL) in {@code slots}. When {@code codecs[i]} is non-null the value is
     * {@code slots[i]} encoded via that codec; otherwise {@code slots[i]} is already a {@code byte[]}.
     */
    private record Resolved(int[] typeOids, Object[] slots, Codec<Object>[] codecs, int[] parameterFormatCodes) {}

    @SuppressWarnings("unchecked")
    private static Resolved resolve(
            List<?> parameters,
            CodecRegistry registry,
            CodecContext context,
            StringType stringType,
            CompositeResolver compositeResolver) {
        int count = parameters.size();
        int[] typeOids = new int[count];
        Object[] slots = new Object[count];
        Codec<Object>[] codecs = new Codec[count];
        for (int i = 0; i < count; i++) {
            resolveOne(parameters.get(i), i, typeOids, slots, codecs, registry, context, stringType, compositeResolver);
        }
        return new Resolved(typeOids, slots, codecs, parameterFormatCodes(codecs, count));
    }

    @SuppressWarnings("unchecked")
    private static Resolved resolve(
            Object[] parameters,
            CodecRegistry registry,
            CodecContext context,
            StringType stringType,
            CompositeResolver compositeResolver) {
        int count = parameters.length;
        int[] typeOids = new int[count];
        Object[] slots = new Object[count];
        Codec<Object>[] codecs = new Codec[count];
        for (int i = 0; i < count; i++) {
            resolveOne(parameters[i], i, typeOids, slots, codecs, registry, context, stringType, compositeResolver);
        }
        return new Resolved(typeOids, slots, codecs, parameterFormatCodes(codecs, count));
    }

    /** Resolves one parameter into {@code typeOids[i]} and {@code slots[i]}/{@code codecs[i]}. */
    private static void resolveOne(
            Object parameter,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs,
            CodecRegistry registry,
            CodecContext context,
            StringType stringType,
            CompositeResolver compositeResolver) {
        if (parameter == null) {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
        } else if (parameter instanceof TypedNull typedNull) {
            typeOids[i] = typedNull.typeOid();
        } else if (parameter instanceof String string) {
            typeOids[i] = ParameterTyping.stringParameterOid(stringType);
            slots[i] = string.getBytes(context.encoding());
        } else if (parameter instanceof PgRange<?> range) {
            resolveRange(registry, context, range, i, typeOids, slots, codecs);
        } else if (parameter instanceof PgMultirange<?> multirange) {
            resolveMultirange(registry, context, multirange, i, typeOids, slots, codecs);
        } else if (parameter instanceof PgComposite composite) {
            resolveComposite(registry, context, composite, i, typeOids, slots, codecs, compositeResolver);
        } else if (parameter instanceof List<?> list) {
            resolveArray(registry, context, list, i, typeOids, slots, codecs, compositeResolver);
        } else {
            resolveWithCodec(registry, context, parameter, i, typeOids, slots, codecs);
        }
    }

    /**
     * The per-parameter format codes: binary for a codec that prefers it (a stable scalar whose OID is
     * already declared, so binary changes only the value bytes -- task 10), else text. Stays the shared
     * empty "all text" array when no parameter is binary, so the common case allocates nothing extra.
     */
    private static int[] parameterFormatCodes(Codec<Object>[] codecs, int count) {
        boolean anyBinary = false;
        for (int i = 0; i < count; i++) {
            if (codecs[i] != null && codecs[i].prefersBinaryParameter()) {
                anyBinary = true;
                break;
            }
        }
        if (!anyBinary) {
            return NO_FORMATS;
        }
        int[] formats = new int[count];
        for (int i = 0; i < count; i++) {
            formats[i] = codecs[i] != null && codecs[i].prefersBinaryParameter()
                    ? ProtocolConstants.FORMAT_BINARY
                    : ProtocolConstants.FORMAT_TEXT;
        }
        return formats;
    }

    private static boolean isBinary(int[] formatCodes, int index) {
        return formatCodes.length > 0 && formatCodes[index] == ProtocolConstants.FORMAT_BINARY;
    }

    static Encoded encode(List<?> parameters, CodecRegistry registry, CodecContext context, StringType stringType) {
        return encode(parameters, registry, context, stringType, null);
    }

    static Encoded encode(
            List<?> parameters,
            CodecRegistry registry,
            CodecContext context,
            StringType stringType,
            CompositeResolver compositeResolver) {
        if (parameters.isEmpty()) {
            return EMPTY;
        }
        Resolved resolved = resolve(parameters, registry, context, stringType, compositeResolver);
        int count = resolved.slots.length;
        byte[][] values = new byte[count][];
        for (int i = 0; i < count; i++) {
            Codec<Object> codec = resolved.codecs[i];
            if (codec == null) {
                values[i] = (byte[]) resolved.slots[i];
            } else if (isBinary(resolved.parameterFormatCodes, i)) {
                values[i] = codec.encodeBinary(resolved.slots[i], context);
            } else {
                values[i] = codec.encodeText(resolved.slots[i], context);
            }
        }
        return new Encoded(resolved.typeOids, resolved.parameterFormatCodes, values);
    }

    static Deferred encodeDeferred(
            List<?> parameters, CodecRegistry registry, CodecContext context, StringType stringType) {
        return encodeDeferred(parameters, registry, context, stringType, null);
    }

    static Deferred encodeDeferred(
            List<?> parameters,
            CodecRegistry registry,
            CodecContext context,
            StringType stringType,
            CompositeResolver compositeResolver) {
        if (parameters.isEmpty()) {
            return DEFERRED_EMPTY;
        }
        return deferred(resolve(parameters, registry, context, stringType, compositeResolver), context);
    }

    /** Write-through resolution over a parameter array (the batch path, no per-set list wrapper -- task 10/6d). */
    static Deferred encodeDeferred(
            Object[] parameters, CodecRegistry registry, CodecContext context, StringType stringType) {
        return encodeDeferred(parameters, registry, context, stringType, null);
    }

    static Deferred encodeDeferred(
            Object[] parameters,
            CodecRegistry registry,
            CodecContext context,
            StringType stringType,
            CompositeResolver compositeResolver) {
        if (parameters.length == 0) {
            return DEFERRED_EMPTY;
        }
        return deferred(resolve(parameters, registry, context, stringType, compositeResolver), context);
    }

    private static Deferred deferred(Resolved resolved, CodecContext context) {
        BindValues values =
                new WriteThroughValues(resolved.slots, resolved.codecs, resolved.parameterFormatCodes, context);
        return new Deferred(resolved.typeOids, resolved.parameterFormatCodes, values);
    }

    /**
     * A {@link BindValues} that encodes each codec-backed parameter straight into the wire buffer when
     * {@code Bind} is serialized: reserve the 4-byte length, write the value, then back-fill the length.
     * Resolution (and any resolution error) already happened eagerly, so this only formats.
     */
    private record WriteThroughValues(Object[] slots, Codec<Object>[] codecs, int[] formatCodes, CodecContext context)
            implements BindValues {
        @Override
        public int count() {
            return slots.length;
        }

        @Override
        public void writeValue(int index, PgWriteBuffer buf) {
            Codec<Object> codec = codecs[index];
            if (codec != null) {
                int lengthSlot = buf.reserveInt();
                if (isBinary(formatCodes, index)) {
                    codec.encodeBinaryTo(buf, slots[index], context);
                } else {
                    codec.encodeTextTo(buf, slots[index], context);
                }
                buf.setInt(lengthSlot, buf.length() - lengthSlot - 4);
                return;
            }
            byte[] bytes = (byte[]) slots[index];
            if (bytes == null) {
                buf.writeInt(-1);
            } else {
                buf.writeInt(bytes.length);
                buf.writeBytes(bytes);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void resolveWithCodec(
            CodecRegistry registry,
            CodecContext context,
            Object parameter,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs) {
        Codec<Object> codec = (Codec<Object>) registry.forType(parameter.getClass());
        if (codec != null) {
            typeOids[i] = codec.primaryOid();
            slots[i] = parameter;
            codecs[i] = codec;
        } else {
            // No codec: send the value's text form and let the server infer the type.
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            slots[i] = parameter.toString().getBytes(context.encoding());
        }
    }

    /**
     * Resolves a range. The element type is erased, so the range codec (and thus the range OID) is
     * resolved from the runtime class of a bound value. When no bound is available (an empty or
     * fully unbounded range) or no range codec matches the element type, the range is sent with the
     * unspecified OID and its text form for the server to infer from context.
     */
    @SuppressWarnings("unchecked")
    private static void resolveRange(
            CodecRegistry registry,
            CodecContext context,
            PgRange<?> range,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs) {
        Class<?> elementType = boundType(range);
        Codec<Object> codec = elementType == null ? null : (Codec<Object>) registry.rangeForElementType(elementType);
        if (codec != null) {
            typeOids[i] = codec.primaryOid();
            slots[i] = range;
            codecs[i] = codec;
        } else {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            slots[i] = range.toString().getBytes(context.encoding());
        }
    }

    @SuppressWarnings("unchecked")
    private static void resolveMultirange(
            CodecRegistry registry,
            CodecContext context,
            PgMultirange<?> multirange,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs) {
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
            typeOids[i] = codec.primaryOid();
            slots[i] = multirange;
            codecs[i] = codec;
        } else {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            slots[i] = multirangeText(multirange).getBytes(context.encoding());
        }
    }

    /**
     * Resolves a {@code List} as a PostgreSQL array. The element type is erased, so the array codec
     * (and thus the array OID) is resolved from the runtime class of the first non-null scalar
     * element, recursing into nested lists for multi-dimensional arrays. An empty or all-null list
     * carries no element type, so it is sent with the unspecified OID and a literal of nulls for the
     * server to infer from context. A {@link PgComposite} element resolves the composite's array
     * type by name via {@code compositeResolver} (mirroring a bare composite parameter, C10.9). A
     * list whose element type has no registered array codec is rejected with a clear error rather
     * than sent with a guessed type.
     */
    @SuppressWarnings("unchecked")
    private static void resolveArray(
            CodecRegistry registry,
            CodecContext context,
            List<?> list,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs,
            CompositeResolver compositeResolver) {
        Object leaf = arrayLeafElement(list);
        if (leaf == null) {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            slots[i] = nullArrayText(list).getBytes(context.encoding());
            return;
        }
        if (leaf instanceof PgComposite composite) {
            resolveCompositeArray(registry, context, list, composite, i, typeOids, slots, codecs, compositeResolver);
            return;
        }
        Codec<Object> codec = (Codec<Object>) registry.arrayForElementType(leaf.getClass());
        if (codec == null) {
            throw new PgException("cannot bind a List parameter: no array type is registered for element type "
                    + leaf.getClass().getName());
        }
        typeOids[i] = codec.primaryOid();
        slots[i] = list;
        codecs[i] = codec;
    }

    /**
     * Resolves a {@code List} of {@link PgComposite} elements as an array of that row type: the
     * array codec (and thus the array OID) comes from the first composite element's type name via
     * {@code compositeResolver}. When the resolver cannot supply it (mid-batch, or the name does not
     * resolve), the array literal of record literals is sent under the unspecified OID for the
     * server to infer from context, mirroring the bare-composite fallback.
     */
    @SuppressWarnings("unchecked")
    private static void resolveCompositeArray(
            CodecRegistry registry,
            CodecContext context,
            List<?> list,
            PgComposite element,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs,
            CompositeResolver compositeResolver) {
        Codec<Object> codec =
                compositeResolver == null ? null : (Codec<Object>) compositeResolver.compositeArray(element.typeName());
        if (codec != null) {
            typeOids[i] = codec.primaryOid();
            slots[i] = list;
            codecs[i] = codec;
        } else {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            slots[i] = renderCompositeArrayLiteral(list, registry, context).getBytes(context.encoding());
        }
    }

    /**
     * Resolves a bound composite (row) parameter. The composite codec (and thus the row-type OID) is
     * resolved from the value's type name via {@code compositeResolver} (the connection's type cache),
     * which returns {@code null} when the connection cannot run the catalog lookup (mid-batch) or the
     * name does not resolve to a composite. In that case the record literal is rendered from each
     * attribute's own codec and sent under the unspecified OID for the server to infer from context
     * (an INSERT column or an explicit {@code ::type} cast).
     */
    @SuppressWarnings("unchecked")
    private static void resolveComposite(
            CodecRegistry registry,
            CodecContext context,
            PgComposite composite,
            int i,
            int[] typeOids,
            Object[] slots,
            Codec<Object>[] codecs,
            CompositeResolver compositeResolver) {
        Codec<Object> codec =
                compositeResolver == null ? null : (Codec<Object>) compositeResolver.composite(composite.typeName());
        if (codec != null) {
            typeOids[i] = codec.primaryOid();
            slots[i] = composite;
            codecs[i] = codec;
        } else {
            typeOids[i] = ParameterTyping.UNTYPED_NULL_OID;
            slots[i] = renderCompositeLiteral(composite.attributes(), registry, context)
                    .getBytes(context.encoding());
        }
    }

    /**
     * Renders a composite literal {@code (f0,f1,...)} without a resolved row-type codec: each non-null
     * attribute is encoded via the codec registered for its own Java type (or its {@code toString} when
     * none is registered), then quoted per {@link CompositeText}. The server-inference fallback for
     * {@link #resolveComposite}.
     */
    @SuppressWarnings("unchecked")
    private static String renderCompositeLiteral(List<?> attributes, CodecRegistry registry, CodecContext context) {
        StringBuilder out = new StringBuilder().append('(');
        for (int field = 0; field < attributes.size(); field++) {
            if (field > 0) {
                out.append(',');
            }
            Object attribute = attributes.get(field);
            if (attribute == null) {
                continue;
            }
            Codec<Object> codec = (Codec<Object>) registry.forType(attribute.getClass());
            String text = codec != null
                    ? new String(codec.encodeText(attribute, context), context.encoding())
                    : attribute.toString();
            CompositeText.appendField(out, text);
        }
        return out.append(')').toString();
    }

    /**
     * The first non-null scalar (leaf) element of a possibly nested list, whose runtime class (or
     * composite type name) selects the array type. Also used by the batch composite pre-pass to spot
     * arrays of composites in a parameter set.
     */
    static Object arrayLeafElement(List<?> list) {
        for (Object element : list) {
            if (element == null) {
                continue;
            }
            if (element instanceof List<?> nested) {
                Object leaf = arrayLeafElement(nested);
                if (leaf != null) {
                    return leaf;
                }
            } else {
                return element;
            }
        }
        return null;
    }

    /**
     * Renders an array literal of record literals ({@code {"(a,b)",NULL}}) without a resolved array
     * codec: each composite element is rendered per {@link #renderCompositeLiteral} and then quoted
     * as an array element (a record literal always contains structural characters, so it is always
     * quoted). The server-inference fallback for {@link #resolveCompositeArray}.
     */
    private static String renderCompositeArrayLiteral(List<?> list, CodecRegistry registry, CodecContext context) {
        StringBuilder out = new StringBuilder("{");
        for (int j = 0; j < list.size(); j++) {
            if (j > 0) {
                out.append(',');
            }
            Object element = list.get(j);
            if (element == null) {
                out.append("NULL");
            } else if (element instanceof List<?> nested) {
                out.append(renderCompositeArrayLiteral(nested, registry, context));
            } else if (element instanceof PgComposite composite) {
                appendQuotedArrayElement(out, renderCompositeLiteral(composite.attributes(), registry, context));
            } else {
                appendQuotedArrayElement(out, element.toString());
            }
        }
        return out.append('}').toString();
    }

    /** Appends an always-quoted array element, doubling the {@code "}/{@code \} escapes. */
    private static void appendQuotedArrayElement(StringBuilder out, String text) {
        out.append('"');
        for (int k = 0; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c == '"' || c == '\\') {
                out.append('\\');
            }
            out.append(c);
        }
        out.append('"');
    }

    /**
     * Renders an array literal for a list that contains only nulls (and nested lists of nulls), the
     * one case the array codec cannot render without an element type.
     */
    private static String nullArrayText(Object value) {
        if (value instanceof List<?> list) {
            StringBuilder out = new StringBuilder("{");
            for (int j = 0; j < list.size(); j++) {
                if (j > 0) {
                    out.append(',');
                }
                out.append(nullArrayText(list.get(j)));
            }
            return out.append('}').toString();
        }
        return "NULL";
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
