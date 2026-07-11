package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.util.ArrayList;
import java.util.List;

/**
 * Codecs for user-defined types resolved per database (C10.9): enums, domains, and composites.
 * Constructed by the connection's type cache from catalog metadata, never seeded globally (user
 * OIDs are per-database, ADR-0004). All decode the server text format (the conservative choice for
 * complex types, ADR-0011).
 */
public final class UserTypeCodecs {

    private UserTypeCodecs() {}

    /** An enum codec: enum labels are plain text, so the value is exposed as its label String. */
    public static Codec<String> enumCodec(int oid) {
        return new EnumCodec(oid);
    }

    /** A domain codec: a domain is a constrained base type, so it decodes exactly as its base. */
    public static Codec<?> domainCodec(int oid, Codec<?> base) {
        return new DomainCodec(oid, base);
    }

    /** A composite (row) codec decoding the record text format into the ordered field values. */
    public static Codec<List> compositeCodec(int oid, List<String> fieldNames, List<Codec<?>> fieldCodecs) {
        return new CompositeCodec(oid, fieldNames, fieldCodecs);
    }

    /** Whether {@code codec} is a composite (row-type) codec, for the composite bind path (C10.9). */
    public static boolean isComposite(Codec<?> codec) {
        return codec instanceof CompositeCodec;
    }

    /**
     * An array codec over a resolved element codec, for user-defined element types whose array is not
     * globally registered (enum[]/composite[]/domain[], C10.8). Decodes the server array text format
     * into nested {@code List}s using the element codec.
     */
    public static Codec<?> arrayCodec(int oid, Codec<?> element) {
        return new ArrayCodecs.ArrayCodec(oid, element);
    }

    static final class EnumCodec extends AbstractCodec<String> {
        EnumCodec(int oid) {
            super(String.class, oid);
        }

        @Override
        protected String decodeText(String text, CodecContext context) {
            return text;
        }
    }

    /** Delegates decode/encode to the domain's base-type codec under the domain's own OID. */
    static final class DomainCodec implements Codec<Object> {
        private final int oid;
        private final Codec<Object> base;

        @SuppressWarnings("unchecked")
        DomainCodec(int oid, Codec<?> base) {
            this.oid = oid;
            this.base = (Codec<Object>) base;
        }

        @Override
        public Class<Object> javaType() {
            return Object.class;
        }

        @Override
        public int[] oids() {
            return new int[] {oid};
        }

        @Override
        public Object decode(ByteSlice value, int formatCode, CodecContext context) {
            return base.decode(value, formatCode, context);
        }

        @Override
        public byte[] encodeText(Object value, CodecContext context) {
            return base.encodeText(value, context);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static final class CompositeCodec extends AbstractCodec<List> {
        private final List<String> fieldNames;
        private final List<Codec<?>> fieldCodecs;

        CompositeCodec(int oid, List<String> fieldNames, List<Codec<?>> fieldCodecs) {
            super(List.class, oid);
            this.fieldNames = List.copyOf(fieldNames);
            this.fieldCodecs = List.copyOf(fieldCodecs);
        }

        /** The composite's field names, in order (parallel to a decoded value's elements). */
        public List<String> fieldNames() {
            return fieldNames;
        }

        @Override
        protected List decodeText(String text, CodecContext context) {
            String trimmed = text.trim();
            if (trimmed.length() < 2 || trimmed.charAt(0) != '(' || trimmed.charAt(trimmed.length() - 1) != ')') {
                throw new PgException("malformed composite value: " + text);
            }
            return parseFields(trimmed.substring(1, trimmed.length() - 1), context);
        }

        private List<Object> parseFields(String inner, CodecContext context) {
            List<Object> values = new ArrayList<>(fieldCodecs.size());
            StringBuilder current = new StringBuilder();
            boolean quoted = false;
            boolean fieldQuoted = false;
            int field = 0;
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (quoted) {
                    if (c == '\\' && i + 1 < inner.length()) {
                        current.append(inner.charAt(++i));
                    } else if (c == '"' && i + 1 < inner.length() && inner.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else if (c == '"') {
                        quoted = false;
                    } else {
                        current.append(c);
                    }
                } else if (c == '"') {
                    quoted = true;
                    fieldQuoted = true;
                } else if (c == ',') {
                    values.add(decodeField(field++, current.toString(), fieldQuoted, context));
                    current.setLength(0);
                    fieldQuoted = false;
                } else {
                    current.append(c);
                }
            }
            values.add(decodeField(field, current.toString(), fieldQuoted, context));
            return values;
        }

        /** An empty, unquoted field is SQL NULL; a quoted empty field is the empty value. */
        private Object decodeField(int field, String raw, boolean fieldQuoted, CodecContext context) {
            if (!fieldQuoted && raw.isEmpty()) {
                return null;
            }
            if (field >= fieldCodecs.size()) {
                return raw; // more fields than expected: surface the raw text rather than fail
            }
            byte[] bytes = raw.getBytes(context.encoding());
            return fieldCodecs
                    .get(field)
                    .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
        }

        /**
         * Renders the ordered attribute values as the record text form {@code (f0,f1,...)}: a null
         * attribute is the empty (unquoted) NULL token, every other field is encoded via its own
         * codec's text form and quoted per {@link CompositeText}. Nested composites compose, since a
         * composite field's codec is itself a {@code CompositeCodec}.
         */
        @Override
        protected String encodeAsText(List value, CodecContext context) {
            if (value.size() != fieldCodecs.size()) {
                throw new PgException(
                        "composite expects " + fieldCodecs.size() + " attributes but got " + value.size());
            }
            StringBuilder out = new StringBuilder().append('(');
            for (int field = 0; field < fieldCodecs.size(); field++) {
                if (field > 0) {
                    out.append(',');
                }
                Object attribute = value.get(field);
                if (attribute == null) {
                    continue; // an empty, unquoted field is read back as SQL NULL
                }
                Codec<Object> codec = (Codec<Object>) fieldCodecs.get(field);
                CompositeText.appendField(out, new String(codec.encodeText(attribute, context), context.encoding()));
            }
            return out.append(')').toString();
        }
    }
}
