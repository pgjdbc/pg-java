package org.postgresql.client.core.codec;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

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
        // The "canonical" flag marks the array type used when binding a List whose elements have a
        // given Java type. Several PG element types map to one Java class (text/varchar/bpchar/name/
        // char/json -> String, int8/oid -> Long); only the canonical array for each Java type is
        // registered for by-element-type lookup, so List<String> binds as text[] and List<Long> as
        // int8[]. The non-canonical arrays still decode and are usable via an explicit OID.
        register(registry, Oids.BOOL_ARRAY, Oids.BOOL, true);
        register(registry, Oids.BYTEA_ARRAY, Oids.BYTEA, true);
        register(registry, Oids.CHAR_ARRAY, Oids.CHAR, false);
        register(registry, Oids.NAME_ARRAY, Oids.NAME, false);
        register(registry, Oids.INT2_ARRAY, Oids.INT2, true);
        register(registry, Oids.INT4_ARRAY, Oids.INT4, true);
        register(registry, Oids.INT8_ARRAY, Oids.INT8, true);
        register(registry, Oids.OID_ARRAY, Oids.OID, false);
        register(registry, Oids.TEXT_ARRAY, Oids.TEXT, true);
        register(registry, Oids.BPCHAR_ARRAY, Oids.BPCHAR, false);
        register(registry, Oids.VARCHAR_ARRAY, Oids.VARCHAR, false);
        register(registry, Oids.FLOAT4_ARRAY, Oids.FLOAT4, true);
        register(registry, Oids.FLOAT8_ARRAY, Oids.FLOAT8, true);
        register(registry, Oids.NUMERIC_ARRAY, Oids.NUMERIC, true);
        register(registry, Oids.UUID_ARRAY, Oids.UUID, true);
        register(registry, Oids.JSON_ARRAY, Oids.JSON, false);
        register(registry, Oids.JSONB_ARRAY, Oids.JSONB, false);
        register(registry, Oids.DATE_ARRAY, Oids.DATE, true);
        register(registry, Oids.TIME_ARRAY, Oids.TIME, true);
        register(registry, Oids.TIMETZ_ARRAY, Oids.TIMETZ, true);
        register(registry, Oids.TIMESTAMP_ARRAY, Oids.TIMESTAMP, true);
        register(registry, Oids.TIMESTAMPTZ_ARRAY, Oids.TIMESTAMPTZ, true);
        register(registry, Oids.INTERVAL_ARRAY, Oids.INTERVAL, true);
    }

    private static void register(CodecRegistry registry, int arrayOid, int elementOid, boolean canonical) {
        // Bootstrap order: the element codec is registered by an earlier register() call in
        // Codecs.defaultRegistry(). Assert it rather than assume it -- a reordering there would
        // otherwise surface as an NPE inside an unrelated codec.
        Codec<?> element = Objects.requireNonNull(
                registry.forOid(elementOid), () -> "no element codec registered for OID " + elementOid);
        ArrayCodec arrayCodec = new ArrayCodec(arrayOid, element);
        registry.register(arrayCodec);
        if (canonical) {
            registry.registerArrayForElement(element.javaType(), arrayCodec);
        }
    }

    /**
     * Element type OIDs whose text form is always safe unquoted inside an array literal: it holds
     * only digits, sign, decimal point, exponent, or hyphens ({@code t}/{@code f} for bool, the
     * hyphenated uuid) -- never a comma, brace, quote, backslash, whitespace, empty string, or the
     * token {@code NULL}. For these the array encoder writes the element straight through the
     * element codec (zero per-element allocation) instead of materializing and scanning its text.
     * Excludes the temporals (their text has a space) and anything textual.
     */
    private static final java.util.Set<Integer> UNQUOTED_ELEMENT_OIDS = java.util.Set.of(
            Oids.INT2, Oids.INT4, Oids.INT8, Oids.OID, Oids.FLOAT4, Oids.FLOAT8, Oids.NUMERIC, Oids.BOOL, Oids.UUID);

    private static final byte[] NULL_BYTES = {'N', 'U', 'L', 'L'};

    @SuppressWarnings({"rawtypes", "unchecked"})
    static final class ArrayCodec extends AbstractCodec<List> {
        private final Codec<?> element;
        private final boolean elementUnquoted;

        ArrayCodec(int oid, Codec<?> element) {
            super(List.class, oid);
            this.element = element;
            this.elementUnquoted = UNQUOTED_ELEMENT_OIDS.contains(element.primaryOid());
        }

        @Override
        protected List decodeText(String text, CodecContext context) {
            return new Parser(text, element, context).parse();
        }

        /** Parses {@code text} with an explicit element delimiter (box arrays use ';'). */
        List decodeText(String text, CodecContext context, char delimiter) {
            return new Parser(text, element, context, (byte) delimiter).parse();
        }

        /**
         * Decodes the PostgreSQL binary array form (N5.5): {@code int32 ndim, int32 hasnull,
         * int32 elemtype}, then per dimension {@code int32 length, int32 lowerbound}, then the
         * elements in row-major order as {@code int32 length}-prefixed values ({@code -1} = NULL),
         * each decoded in binary by the element codec. Nests into {@link List}s per dimension, matching
         * {@link #decodeText}.
         */
        @Override
        protected List decodeBinary(ByteSlice value, CodecContext context) {
            return new BinaryDecoder(value, element, context).decode();
        }

        /**
         * An array prefers binary exactly when its element type does, so a binary array is requested
         * only when every element can be binary-decoded (e.g. int4[]/numeric[] go binary; text[],
         * jsonb[], and the text-only temporals stay text).
         */
        @Override
        public int preferredFormat() {
            return element.preferredFormat();
        }

        /**
         * Whether this array binds in binary -- delegated to the element (as {@link #preferredFormat}
         * is). When the element prefers binary (int4/int8/float8/timestamp/...), the array is written
         * straight into the wire buffer by {@link #encodeBinaryTo}, avoiding the per-element
         * {@code byte[]}/{@code String} churn of the text-literal path ({@link #render}) -- the batch
         * array-rewrite win. text[]/json[] and other text-only elements stay on the text path.
         */
        @Override
        public boolean prefersBinaryParameter() {
            return element.prefersBinaryParameter();
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, List value, CodecContext context) {
            new BinaryEncoder(buf, element, context).encode(value);
        }

        @Override
        protected String encodeAsText(List value, CodecContext context) {
            return render(value, context);
        }

        /**
         * Write-through array-literal encode (N5.7): appends straight into the wire buffer instead
         * of building the whole literal as a String (the {@link #render} path, which allocates a
         * StringBuilder plus a String and byte[] per element). For an unquoted element type
         * ({@link #UNQUOTED_ELEMENT_OIDS}) the element goes through its own write-through encode with
         * zero per-element allocation; other element types keep the exact quoting semantics by
         * materializing and scanning their text. {@code encodeAsText}/{@code render} stay for
         * {@code getString} parity and the by-value {@code encodeText}.
         */
        @Override
        public void encodeTextTo(PgWriteBuffer buf, List value, CodecContext context) {
            renderTo(buf, value, context);
        }

        private void renderTo(PgWriteBuffer buf, Object value, CodecContext context) {
            if (value instanceof List<?> list) {
                buf.writeByte('{');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        buf.writeByte(',');
                    }
                    renderTo(buf, list.get(i), context);
                }
                buf.writeByte('}');
                return;
            }
            if (value == null) {
                buf.writeBytes(NULL_BYTES);
                return;
            }
            if (elementUnquoted) {
                ((Codec<Object>) element).encodeTextTo(buf, value, context);
                return;
            }
            // A quote-needing (or possibly-needing) element: preserve the exact String-based
            // quoting, but write its bytes straight to the buffer rather than into an outer literal.
            byte[] bytes = ((Codec<Object>) element).encodeText(value, context);
            String quoted = quoteIfNeeded(new String(bytes, context.encoding()));
            buf.writeBytes(quoted.getBytes(context.encoding()));
        }

        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            // getString parity across wire formats (N1.21): a binary array renders as
            // PostgreSQL's array literal ({1,2,3}, NULL, quoting), not List.toString().
            // Elements render through their text-encode form, which matches the server's
            // output for the scalar families -- the temporals' encode form ('T' separator)
            // is the known residual divergence inside array literals.
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context);
            }
            return render(decodeBinary(value, context), context);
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

    /** Reads the binary array wire format into nested {@link List}s, row-major, per dimension. */
    private static final class BinaryDecoder {

        /** PostgreSQL's MAXDIM: the server never sends an array with more dimensions. */
        private static final int MAX_DIMENSIONS = 6;

        private final ByteSlice slice;
        private final Codec<?> element;
        private final CodecContext context;
        private int pos;

        BinaryDecoder(ByteSlice slice, Codec<?> element, CodecContext context) {
            this.slice = slice;
            this.element = element;
            this.context = context;
        }

        List<Object> decode() {
            if (slice.length() < 12) {
                throw new PgException("binary array header truncated: " + slice.length() + " bytes");
            }
            int ndim = readInt();
            readInt(); // hasnull flag: element lengths already distinguish NULL, so it is not needed
            readInt(); // element OID: the codec is already selected by the column type
            if (ndim == 0) {
                return new ArrayList<>();
            }
            if (ndim < 0 || ndim > MAX_DIMENSIONS) {
                // The server never sends more than MAXDIM (6) dimensions; a bigger count is
                // corrupt and would otherwise size the dims array before any bounds check (N1.21).
                throw new PgException("invalid binary array dimension count: " + ndim);
            }
            int[] dims = new int[ndim];
            long total = 1;
            for (int d = 0; d < ndim; d++) {
                dims[d] = readInt();
                readInt(); // lower bound: ignored (the decoded lists are 0-based)
                if (dims[d] < 0) {
                    throw new PgException("invalid binary array dimension length: " + dims[d]);
                }
                total *= dims[d];
                if (total > Integer.MAX_VALUE) {
                    throw new PgException("binary array element count overflows: " + total);
                }
            }
            // Every element carries at least its 4-byte length word, so a dims product the
            // remaining bytes cannot hold is corrupt; checking here bounds the list allocation.
            if (total * 4L > slice.length() - pos) {
                throw new PgException("binary array claims " + total + " elements but only " + (slice.length() - pos)
                        + " bytes remain");
            }
            return buildDimension(dims, 0);
        }

        private List<Object> buildDimension(int[] dims, int depth) {
            int count = dims[depth];
            boolean last = depth == dims.length - 1;
            List<Object> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                out.add(last ? readElement() : buildDimension(dims, depth + 1));
            }
            return out;
        }

        private @Nullable Object readElement() {
            int len = readInt();
            if (len == -1) {
                return null;
            }
            if (len < 0) {
                throw new PgException("invalid binary array element length: " + len);
            }
            if (len > slice.length() - pos) {
                // The element slice is a window into the shared frame buffer; an unchecked
                // length would read past this value into neighboring columns' bytes (N1.21).
                throw new PgException("binary array element length " + len + " exceeds the remaining "
                        + (slice.length() - pos) + " value bytes");
            }
            ByteSlice elem = new ByteSlice(slice.array(), slice.offset() + pos, len);
            pos += len;
            return element.decode(elem, ProtocolConstants.FORMAT_BINARY, context);
        }

        private int readInt() {
            int b0 = slice.at(pos) & 0xFF;
            int b1 = slice.at(pos + 1) & 0xFF;
            int b2 = slice.at(pos + 2) & 0xFF;
            int b3 = slice.at(pos + 3) & 0xFF;
            pos += 4;
            return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
        }
    }

    /**
     * Writes nested {@link List}s as the PostgreSQL binary array wire format -- the mirror of
     * {@link BinaryDecoder}: {@code int32 ndim, int32 hasnull, int32 elemtype}, then per dimension
     * {@code int32 length, int32 lowerbound}, then the elements row-major as {@code int32
     * length}-prefixed binary values ({@code -1} = NULL). Each element goes straight into the buffer
     * via the element codec's {@code encodeBinaryTo}, so no intermediate {@code String}/{@code byte[]}
     * is allocated per element. Only reached when the element prefers binary parameters.
     */
    private static final class BinaryEncoder {

        private final PgWriteBuffer buf;
        private final Codec<Object> element;
        private final CodecContext context;
        private int ndim;

        @SuppressWarnings("unchecked")
        BinaryEncoder(PgWriteBuffer buf, Codec<?> element, CodecContext context) {
            this.buf = buf;
            this.element = (Codec<Object>) element;
            this.context = context;
        }

        void encode(List<?> value) {
            // Dimensions come from the leftmost spine; writeLevel then verifies the array is
            // rectangular (every sibling at a depth has the same length) as it walks the rest.
            int[] dims = new int[BinaryDecoder.MAX_DIMENSIONS];
            long total = 1;
            Object node = value;
            while (node instanceof List<?> level) {
                if (ndim == dims.length) {
                    throw new PgException(
                            "array exceeds PostgreSQL's " + BinaryDecoder.MAX_DIMENSIONS + "-dimension maximum");
                }
                dims[ndim++] = level.size();
                total *= level.size();
                if (level.isEmpty()) {
                    break;
                }
                node = level.get(0);
            }
            // PostgreSQL stores every empty array (at any nesting) as a zero-dimension array, which
            // BinaryDecoder reads back as an empty list.
            if (total == 0) {
                buf.writeInt(0); // ndim
                buf.writeInt(0); // hasnull
                buf.writeInt(element.primaryOid()); // element type OID
                return;
            }
            buf.writeInt(ndim);
            buf.writeInt(hasNull(value) ? 1 : 0);
            buf.writeInt(element.primaryOid());
            for (int d = 0; d < ndim; d++) {
                buf.writeInt(dims[d]);
                buf.writeInt(1); // lower bound: the decoded lists are 0-based; PostgreSQL's default is 1
            }
            writeLevel(value, dims, 0);
        }

        private void writeLevel(List<?> level, int[] dims, int depth) {
            if (level.size() != dims[depth]) {
                throw new PgException("ragged array: dimension " + (depth + 1) + " has rows of differing length");
            }
            if (depth == ndim - 1) {
                for (Object value : level) {
                    writeElement(value);
                }
            } else {
                for (Object value : level) {
                    if (!(value instanceof List<?> sub)) {
                        throw new PgException("irregular array: expected a nested array at dimension " + (depth + 2));
                    }
                    writeLevel(sub, dims, depth + 1);
                }
            }
        }

        private void writeElement(Object value) {
            if (value == null) {
                buf.writeInt(-1);
                return;
            }
            int lengthSlot = buf.reserveInt();
            element.encodeBinaryTo(buf, value, context);
            buf.setInt(lengthSlot, buf.length() - lengthSlot - 4);
        }

        private static boolean hasNull(Object node) {
            if (node == null) {
                return true;
            }
            if (node instanceof List<?> level) {
                for (Object child : level) {
                    if (hasNull(child)) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /**
     * A small recursive-descent parser for the array text format, operating over the value's
     * <em>bytes</em> (N5.7): the structural characters ({@code { } " \ ,} and whitespace) are all
     * ASCII single-byte and never collide with a UTF-8 continuation byte, so a leaf element is a
     * byte range sliced straight out of the value with a reused {@link ByteSlice}, so decoding an
     * element allocates nothing (a char-based parser costs roughly five objects per element in
     * {@code substring}/{@code getBytes}/{@code ByteSlice}). An escaped quoted element is unescaped
     * into a per-element scratch array, which is the rare path. The value is trimmed at the String
     * level first, so Unicode whitespace around the whole literal goes too, then encoded once.
     */
    private static final class Parser {
        private static final byte[] EMPTY = new byte[0];

        private final byte[] b;
        private final int end;
        private final Codec<?> element;
        private final CodecContext context;
        private final ByteSlice slice = new ByteSlice(EMPTY, 0, 0);

        /** The element delimiter, ',' for every built-in type except box, which uses ';'. */
        private final byte delimiter;

        private int i;

        Parser(String text, Codec<?> element, CodecContext context) {
            this(text, element, context, (byte) ',');
        }

        Parser(String text, Codec<?> element, CodecContext context, byte delimiter) {
            this.delimiter = delimiter;
            this.b = text.trim().getBytes(context.encoding());
            this.end = b.length;
            this.element = element;
            this.context = context;
        }

        List<Object> parse() {
            skipDimensionPrefix();
            skipWhitespace();
            if (i >= end || b[i] != '{') {
                throw new PgException("malformed array value: " + text());
            }
            return parseArray(1);
        }

        /** Skips an optional explicit-bounds prefix such as {@code [1:3]=} or {@code [-2:0][1:2]=}. */
        private void skipDimensionPrefix() {
            if (i < end && b[i] == '[') {
                while (i < end && b[i] != '=') {
                    i++;
                }
                if (i >= end) {
                    throw new PgException("malformed array dimension prefix: " + text());
                }
                i++; // consume '='
            }
        }

        private List<Object> parseArray(int depth) {
            // The recursion is one frame per '{', and the value comes from the server: a few thousand
            // nested braces would otherwise overflow the stack. The binary decoder enforces the same
            // bound.
            if (depth > BinaryDecoder.MAX_DIMENSIONS) {
                throw new PgException(
                        "array exceeds PostgreSQL's " + BinaryDecoder.MAX_DIMENSIONS + "-dimension maximum");
            }
            i++; // consume '{'
            List<Object> out = new ArrayList<>();
            skipWhitespace();
            if (i < end && b[i] == '}') {
                i++;
                return out;
            }
            while (true) {
                skipWhitespace();
                if (i >= end) {
                    throw new PgException("unterminated array value: " + text());
                }
                out.add(b[i] == '{' ? parseArray(depth + 1) : parseElement());
                skipWhitespace();
                if (i >= end) {
                    throw new PgException("unterminated array value: " + text());
                }
                byte c = b[i++];
                if (c == delimiter) {
                    continue;
                }
                if (c == '}') {
                    break;
                }
                throw new PgException("malformed array value near index " + (i - 1) + ": " + text());
            }
            return out;
        }

        private @Nullable Object parseElement() {
            if (b[i] == '"') {
                return decodeQuoted();
            }
            int start = i;
            while (i < end && b[i] != delimiter && b[i] != '}') {
                i++;
            }
            // An unquoted element is trimmed at both ends and nowhere else, which is what array_in
            // does; a quoted one keeps its whitespace exactly, which is why this is not done there.
            int from = start;
            int to = i;
            while (from < to && isAsciiWhitespace(b[from])) {
                from++;
            }
            while (to > from && isAsciiWhitespace(b[to - 1])) {
                to--;
            }
            if (isNullToken(from, to)) {
                return null; // an unquoted NULL is the SQL null; a quoted "NULL" is the string
            }
            return decodeRange(b, from, to - from);
        }

        /** Unescapes a {@code "..."} element into a scratch array and decodes it. */
        private Object decodeQuoted() {
            i++; // consume opening quote
            byte[] out = new byte[Math.min(16, end - i)];
            int n = 0;
            while (i < end) {
                byte c = b[i];
                if (c == '\\' && i + 1 < end) {
                    out = append(out, n++, b[i + 1]);
                    i += 2;
                } else if (c == '"' && i + 1 < end && b[i + 1] == '"') {
                    out = append(out, n++, (byte) '"');
                    i += 2;
                } else if (c == '"') {
                    i++;
                    return decodeRange(out, 0, n);
                } else {
                    out = append(out, n++, c);
                    i++;
                }
            }
            throw new PgException("unterminated quoted array element: " + text());
        }

        private static byte[] append(byte[] out, int n, byte value) {
            if (n == out.length) {
                out = java.util.Arrays.copyOf(out, out.length == 0 ? 8 : out.length * 2);
            }
            out[n] = value;
            return out;
        }

        private Object decodeRange(byte[] bytes, int offset, int length) {
            return element.decode(slice.set(bytes, offset, length), ProtocolConstants.FORMAT_TEXT, context);
        }

        /** Whether the raw token {@code [from, to)} is the case-insensitive word {@code NULL}. */
        private boolean isNullToken(int from, int to) {
            if (to - from != 4) {
                return false;
            }
            return (b[from] | 0x20) == 'n'
                    && (b[from + 1] | 0x20) == 'u'
                    && (b[from + 2] | 0x20) == 'l'
                    && (b[from + 3] | 0x20) == 'l';
        }

        private void skipWhitespace() {
            while (i < end && isAsciiWhitespace(b[i])) {
                i++;
            }
        }

        /**
         * PostgreSQL's own {@code array_isspace}: space, tab, newline, carriage return, form feed and
         * vertical tab, and nothing else. Notably not the Unicode spaces -- {@code array_in} keeps a
         * U+00A0 or U+2001 at the edge of an unquoted element, so trimming one here would drop a
         * character the server considers part of the value.
         */
        private static boolean isAsciiWhitespace(byte c) {
            return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == 0x0B;
        }

        private String text() {
            return new String(b, context.encoding());
        }
    }
}
