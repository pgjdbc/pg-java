package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.util.ArrayList;
import java.util.List;

/**
 * Array codecs (C10.8). A single {@link ArrayCodec} captures the element codec and parses the
 * server's array text format into nested {@link List}s: comma-separated elements between braces,
 * {@code NULL} for null elements, double-quoted elements (with backslash and {@code ""} escaping)
 * for values that need it, nested braces for multi-dimensional arrays, and an optional
 * {@code [lower:upper]=} dimension prefix for non-default lower bounds (parsed and skipped).
 *
 * <p>Decodes to {@code List<Object>}; a multi-dimensional array becomes nested lists. Encoding
 * renders a {@code List} (or nested lists) back to an array literal, quoting elements that need it.
 * Text is the conservative format for arrays (ADR-0011).
 */
final class ArrayCodecs {

    private ArrayCodecs() {}

    static void register(CodecRegistry registry) {
        register(registry, Oids.BOOL_ARRAY, Oids.BOOL);
        register(registry, Oids.BYTEA_ARRAY, Oids.BYTEA);
        register(registry, Oids.CHAR_ARRAY, Oids.CHAR);
        register(registry, Oids.NAME_ARRAY, Oids.NAME);
        register(registry, Oids.INT2_ARRAY, Oids.INT2);
        register(registry, Oids.INT4_ARRAY, Oids.INT4);
        register(registry, Oids.INT8_ARRAY, Oids.INT8);
        register(registry, Oids.OID_ARRAY, Oids.OID);
        register(registry, Oids.TEXT_ARRAY, Oids.TEXT);
        register(registry, Oids.BPCHAR_ARRAY, Oids.BPCHAR);
        register(registry, Oids.VARCHAR_ARRAY, Oids.VARCHAR);
        register(registry, Oids.FLOAT4_ARRAY, Oids.FLOAT4);
        register(registry, Oids.FLOAT8_ARRAY, Oids.FLOAT8);
        register(registry, Oids.NUMERIC_ARRAY, Oids.NUMERIC);
        register(registry, Oids.UUID_ARRAY, Oids.UUID);
        register(registry, Oids.JSON_ARRAY, Oids.JSON);
        register(registry, Oids.JSONB_ARRAY, Oids.JSONB);
        register(registry, Oids.DATE_ARRAY, Oids.DATE);
        register(registry, Oids.TIME_ARRAY, Oids.TIME);
        register(registry, Oids.TIMETZ_ARRAY, Oids.TIMETZ);
        register(registry, Oids.TIMESTAMP_ARRAY, Oids.TIMESTAMP);
        register(registry, Oids.TIMESTAMPTZ_ARRAY, Oids.TIMESTAMPTZ);
        register(registry, Oids.INTERVAL_ARRAY, Oids.INTERVAL);
    }

    private static void register(CodecRegistry registry, int arrayOid, int elementOid) {
        registry.register(new ArrayCodec(arrayOid, registry.forOid(elementOid)));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static final class ArrayCodec extends AbstractCodec<List> {
        private final Codec<?> element;

        ArrayCodec(int oid, Codec<?> element) {
            super(List.class, oid);
            this.element = element;
        }

        @Override
        protected List decodeText(String text, CodecContext context) {
            return new Parser(text, element, context).parse();
        }

        @Override
        protected String encodeAsText(List value, CodecContext context) {
            return render(value, context);
        }

        private String render(Object value, CodecContext context) {
            if (value instanceof List<?> list) {
                StringBuilder out = new StringBuilder("{");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    out.append(render(list.get(i), context));
                }
                return out.append('}').toString();
            }
            if (value == null) {
                return "NULL";
            }
            byte[] bytes = ((Codec<Object>) element).encodeText(value, context);
            return quoteIfNeeded(new String(bytes, context.encoding()));
        }

        private static String quoteIfNeeded(String text) {
            boolean needsQuote = text.isEmpty() || text.equalsIgnoreCase("NULL");
            for (int i = 0; i < text.length() && !needsQuote; i++) {
                char c = text.charAt(i);
                needsQuote = c == '{' || c == '}' || c == ',' || c == '"' || c == '\\' || Character.isWhitespace(c);
            }
            if (!needsQuote) {
                return text;
            }
            StringBuilder out = new StringBuilder(text.length() + 2).append('"');
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '"' || c == '\\') {
                    out.append('\\');
                }
                out.append(c);
            }
            return out.append('"').toString();
        }
    }

    /** A small recursive-descent parser for the array text format. */
    private static final class Parser {
        private final String s;
        private final Codec<?> element;
        private final CodecContext context;
        private int i;

        Parser(String text, Codec<?> element, CodecContext context) {
            this.s = text.trim();
            this.element = element;
            this.context = context;
        }

        List<Object> parse() {
            skipDimensionPrefix();
            skipWhitespace();
            if (i >= s.length() || s.charAt(i) != '{') {
                throw new PgException("malformed array value: " + s);
            }
            return parseArray();
        }

        /** Skips an optional explicit-bounds prefix such as {@code [1:3]=} or {@code [-2:0][1:2]=}. */
        private void skipDimensionPrefix() {
            if (i < s.length() && s.charAt(i) == '[') {
                int eq = s.indexOf('=', i);
                if (eq < 0) {
                    throw new PgException("malformed array dimension prefix: " + s);
                }
                i = eq + 1;
            }
        }

        private List<Object> parseArray() {
            i++; // consume '{'
            List<Object> out = new ArrayList<>();
            skipWhitespace();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return out;
            }
            while (true) {
                skipWhitespace();
                if (i >= s.length()) {
                    throw new PgException("unterminated array value: " + s);
                }
                out.add(s.charAt(i) == '{' ? parseArray() : parseElement());
                skipWhitespace();
                if (i >= s.length()) {
                    throw new PgException("unterminated array value: " + s);
                }
                char c = s.charAt(i++);
                if (c == ',') {
                    continue;
                }
                if (c == '}') {
                    break;
                }
                throw new PgException("malformed array value near index " + (i - 1) + ": " + s);
            }
            return out;
        }

        private Object parseElement() {
            if (s.charAt(i) == '"') {
                return decode(parseQuoted());
            }
            int start = i;
            while (i < s.length() && s.charAt(i) != ',' && s.charAt(i) != '}') {
                i++;
            }
            String token = s.substring(start, i).trim();
            if (token.equalsIgnoreCase("NULL")) {
                return null; // an unquoted NULL is the SQL null; a quoted "NULL" is the string
            }
            return decode(token);
        }

        private String parseQuoted() {
            i++; // consume opening quote
            StringBuilder out = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    out.append(s.charAt(i + 1));
                    i += 2;
                } else if (c == '"' && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    out.append('"');
                    i += 2;
                } else if (c == '"') {
                    i++;
                    return out.toString();
                } else {
                    out.append(c);
                    i++;
                }
            }
            throw new PgException("unterminated quoted array element: " + s);
        }

        private Object decode(String elementText) {
            byte[] bytes = elementText.getBytes(context.encoding());
            return element.decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
        }

        private void skipWhitespace() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }
    }
}
