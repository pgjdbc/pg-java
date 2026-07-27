package org.postgresql.client.core.codec;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgComposite;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

/**
 * Codecs for user-defined types resolved per database (C10.9): enums, domains, and composites.
 * Constructed by the connection's type cache from catalog metadata, never seeded globally (user
 * OIDs are per-database, ADR-0004). All decode the server text format (the conservative choice for
 * complex types, ADR-0011).
 */
@Experimental
public final class UserTypeCodecs {

    private UserTypeCodecs() {}

    /**
     * An enum codec: enum labels are plain text, so the value is exposed as its label String. The
     * type name is carried so metadata can report the enum's own name rather than "unknown" -- the
     * catalog lookup that resolved the type already had it.
     */
    public static Codec<String> enumCodec(int oid, String typeName) {
        return new EnumCodec(oid, typeName);
    }

    /**
     * A domain codec: a domain is a constrained base type, so it decodes exactly as its base. Its own
     * name is carried rather than the base's, since that is the type the column is declared as.
     */
    public static Codec<?> domainCodec(int oid, String typeName, Codec<?> base) {
        return new DomainCodec(oid, typeName, base);
    }

    /**
     * A composite (row) codec decoding the record text format into a {@link PgComposite} carrying
     * the type name and the ordered field values, the same shape the bind path accepts -- so a
     * decoded composite can be bound back as a parameter unchanged.
     */
    public static Codec<PgComposite> compositeCodec(
            int oid, String typeName, List<String> fieldNames, List<Codec<?>> fieldCodecs) {
        return new CompositeCodec(oid, typeName, fieldNames, fieldCodecs);
    }

    /** Whether {@code codec} is a composite (row-type) codec, for the composite bind path (C10.9). */
    public static boolean isComposite(@Nullable Codec<?> codec) {
        return codec instanceof CompositeCodec;
    }

    /** Whether {@code codec} is an array codec, for the composite-array bind path (C10.9). */
    public static boolean isArray(@Nullable Codec<?> codec) {
        return codec instanceof ArrayCodecs.ArrayCodec;
    }

    /**
     * An array codec over a resolved element codec, for user-defined element types whose array is not
     * globally registered (enum[]/composite[]/domain[], C10.8). Decodes the server array text format
     * into nested {@code List}s using the element codec.
     */
    public static Codec<?> arrayCodec(int oid, Codec<?> element) {
        return new ArrayCodecs.ArrayCodec(oid, element);
    }

    /**
     * Decodes an array literal through {@code arrayCodec} with an explicit element delimiter. Every
     * built-in type separates elements with a comma; {@code box} uses a semicolon, and a
     * user-defined type declares its own in {@code pg_type.typdelim}.
     */
    public static List<?> decodeArrayText(Codec<?> arrayCodec, String literal, CodecContext context, char delimiter) {
        return ((ArrayCodecs.ArrayCodec) arrayCodec).decodeText(literal, context, delimiter);
    }

    static final class EnumCodec extends AbstractCodec<String> {
        private final String typeName;

        EnumCodec(int oid, String typeName) {
            super(String.class, oid);
            this.typeName = typeName;
        }

        @Override
        public String typeName() {
            return typeName;
        }

        @Override
        protected String decodeText(String text, CodecContext context) {
            return text;
        }
    }

    /** Delegates decode/encode to the domain's base-type codec under the domain's own OID. */
    static final class DomainCodec implements Codec<Object> {
        private final int oid;
        private final String typeName;
        private final Codec<Object> base;

        @SuppressWarnings("unchecked")
        DomainCodec(int oid, String typeName, Codec<?> base) {
            this.oid = oid;
            this.typeName = typeName;
            this.base = (Codec<Object>) base;
        }

        @Override
        public String typeName() {
            return typeName;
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

    @SuppressWarnings("unchecked")
    static final class CompositeCodec extends AbstractCodec<PgComposite> {
        private final String typeName;
        private final List<String> fieldNames;
        private final List<Codec<?>> fieldCodecs;

        CompositeCodec(int oid, String typeName, List<String> fieldNames, List<Codec<?>> fieldCodecs) {
            super(PgComposite.class, oid);
            this.typeName = typeName;
            this.fieldNames = List.copyOf(fieldNames);
            this.fieldCodecs = List.copyOf(fieldCodecs);
        }

        /** The composite's type name, as reported by the catalog ({@code regtype} form). */
        public String typeName() {
            return typeName;
        }

        /** The composite's field names, in order (parallel to a decoded value's elements). */
        public List<String> fieldNames() {
            return fieldNames;
        }

        @Override
        protected PgComposite decodeText(String text, CodecContext context) {
            String trimmed = text.trim();
            if (trimmed.length() < 2 || trimmed.charAt(0) != '(' || trimmed.charAt(trimmed.length() - 1) != ')') {
                throw new PgException("malformed composite value: " + text);
            }
            return new PgComposite(typeName, parseFields(trimmed.substring(1, trimmed.length() - 1), context));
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
        private @Nullable Object decodeField(int field, String raw, boolean fieldQuoted, CodecContext context) {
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
         * Renders the attribute values as the record text form {@code (f0,f1,...)}: a null attribute
         * is the empty (unquoted) NULL token, every other field is encoded via its own codec's text
         * form and quoted per {@link CompositeText}. Nested composites compose, since a composite
         * field's codec is itself a {@code CompositeCodec}; a nested field given as a bare attribute
         * {@code List} (without a type name) is accepted and wrapped as this field's row type.
         */
        @Override
        protected String encodeAsText(PgComposite value, CodecContext context) {
            List<Object> attributes = value.attributes();
            if (attributes.size() != fieldCodecs.size()) {
                throw new PgException(
                        "composite expects " + fieldCodecs.size() + " attributes but got " + attributes.size());
            }
            StringBuilder out = new StringBuilder().append('(');
            for (int field = 0; field < fieldCodecs.size(); field++) {
                if (field > 0) {
                    out.append(',');
                }
                Object attribute = attributes.get(field);
                if (attribute == null) {
                    continue; // an empty, unquoted field is read back as SQL NULL
                }
                if (fieldCodecs.get(field) instanceof CompositeCodec nested && attribute instanceof List<?> bare) {
                    attribute = new PgComposite(nested.typeName(), (List<Object>) bare);
                }
                Codec<Object> codec = (Codec<Object>) fieldCodecs.get(field);
                CompositeText.appendField(out, new String(codec.encodeText(attribute, context), context.encoding()));
            }
            return out.append(')').toString();
        }
    }
}
