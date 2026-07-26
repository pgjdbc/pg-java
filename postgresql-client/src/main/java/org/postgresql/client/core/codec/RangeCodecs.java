package org.postgresql.client.core.codec;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgMultirange;
import org.postgresql.client.core.PgRange;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

/**
 * Range and multirange codecs (C10.10). Each codec captures the element ("subtype") codec at
 * registration and decodes the server's text format: {@code [lower,upper)} with inclusive/exclusive
 * bounds, an empty bound for an infinite side, {@code empty} for the empty range, and
 * {@code {r1,r2,...}} for a multirange (PG14+). Bounds that the server quoted are unquoted before
 * the element codec sees them. Text is the conservative format for these complex types (ADR-0011).
 */
final class RangeCodecs {

    // A class literal cannot carry a type argument, so the wildcard is reintroduced through
    // Class<?>. The codec genuinely handles any element type -- that is what the wildcard says --
    // and the erasure is identical either way.
    @SuppressWarnings("unchecked")
    private static Class<PgRange<?>> rangeClass() {
        return (Class<PgRange<?>>) (Class<?>) PgRange.class;
    }

    @SuppressWarnings("unchecked")
    private static Class<PgMultirange<?>> multirangeClass() {
        return (Class<PgMultirange<?>>) (Class<?>) PgMultirange.class;
    }

    private RangeCodecs() {}

    static void register(CodecRegistry registry) {
        registerRange(registry, Oids.INT4RANGE, Oids.INT4, Oids.INT4MULTIRANGE);
        registerRange(registry, Oids.INT8RANGE, Oids.INT8, Oids.INT8MULTIRANGE);
        registerRange(registry, Oids.NUMRANGE, Oids.NUMERIC, Oids.NUMMULTIRANGE);
        registerRange(registry, Oids.DATERANGE, Oids.DATE, Oids.DATEMULTIRANGE);
        registerRange(registry, Oids.TSRANGE, Oids.TIMESTAMP, Oids.TSMULTIRANGE);
        registerRange(registry, Oids.TSTZRANGE, Oids.TIMESTAMPTZ, Oids.TSTZMULTIRANGE);
    }

    private static void registerRange(CodecRegistry registry, int rangeOid, int elementOid, int multirangeOid) {
        // Bootstrap order, as in ArrayCodecs.register: the element codec is already registered.
        Codec<?> element = Objects.requireNonNull(
                registry.forOid(elementOid), () -> "no element codec registered for OID " + elementOid);
        RangeCodec rangeCodec = new RangeCodec(rangeOid, element);
        MultirangeCodec multirangeCodec = new MultirangeCodec(multirangeOid, element);
        registry.register(rangeCodec);
        registry.register(multirangeCodec);
        registry.registerRangeForElement(element.javaType(), rangeCodec, multirangeCodec);
    }

    /** Decodes a wire bound (already unquoted) into an element value via the element codec. */
    private static Object decodeBound(Codec<?> element, String bound, CodecContext context) {
        byte[] bytes = bound.getBytes(context.encoding());
        return element.decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    static final class RangeCodec extends AbstractCodec<PgRange<?>> {
        private final Codec<?> element;

        RangeCodec(int oid, Codec<?> element) {
            super(rangeClass(), oid);
            this.element = element;
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected PgRange decodeText(String text, CodecContext context) {
            return parse(element, text.trim(), context);
        }

        @Override
        protected String encodeAsText(PgRange<?> value, CodecContext context) {
            return render(element, value, context);
        }

        /** Renders a range as {@code empty} or {@code [lower,upper)}, bounds via the element codec. */
        @SuppressWarnings({"unchecked", "rawtypes"})
        static String render(Codec<?> element, PgRange value, CodecContext context) {
            if (value.isEmpty()) {
                return "empty";
            }
            return (value.isLowerInclusive() ? "[" : "(")
                    + renderBound((Codec) element, value.lower(), context)
                    + ","
                    + renderBound((Codec) element, value.upper(), context)
                    + (value.isUpperInclusive() ? "]" : ")");
        }

        private static String renderBound(Codec<Object> element, @Nullable Object bound, CodecContext context) {
            if (bound == null) {
                return ""; // an unbounded (infinite) side
            }
            String text = new String(element.encodeText(bound, context), context.encoding());
            return quoteBoundIfNeeded(text);
        }

        /** Quotes a bound token when it is empty or contains range punctuation or whitespace. */
        private static String quoteBoundIfNeeded(String text) {
            boolean needsQuote = text.isEmpty();
            for (int i = 0; i < text.length() && !needsQuote; i++) {
                char c = text.charAt(i);
                needsQuote = c == '"'
                        || c == '\\'
                        || c == '('
                        || c == ')'
                        || c == '['
                        || c == ']'
                        || c == ','
                        || Character.isWhitespace(c);
            }
            if (!needsQuote) {
                return text;
            }
            StringBuilder sb = new StringBuilder(text.length() + 2).append('"');
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '"' || c == '\\') {
                    sb.append('\\');
                }
                sb.append(c);
            }
            return sb.append('"').toString();
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        static PgRange parse(Codec<?> element, String text, CodecContext context) {
            if (text.equalsIgnoreCase("empty")) {
                return PgRange.empty();
            }
            if (text.length() < 3) {
                throw new PgException("malformed range value: " + text);
            }
            boolean lowerInclusive = text.charAt(0) == '[';
            boolean upperInclusive = text.charAt(text.length() - 1) == ']';
            String inner = text.substring(1, text.length() - 1);
            String[] bounds = splitBounds(inner);
            Object lower = bounds[0].isEmpty() ? null : decodeBound(element, bounds[0], context);
            Object upper = bounds[1].isEmpty() ? null : decodeBound(element, bounds[1], context);
            return new PgRange(lower, lowerInclusive, upper, upperInclusive);
        }

        /** Splits the two bounds at the top-level comma, unquoting each quoted bound. */
        private static String[] splitBounds(String inner) {
            StringBuilder current = new StringBuilder();
            List<String> parts = new ArrayList<>(2);
            boolean quoted = false;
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
                } else if (c == ',') {
                    parts.add(current.toString());
                    current.setLength(0);
                } else {
                    current.append(c);
                }
            }
            parts.add(current.toString());
            if (parts.size() != 2) {
                throw new PgException("range must have exactly two bounds: " + inner);
            }
            return new String[] {parts.get(0), parts.get(1)};
        }
    }

    static final class MultirangeCodec extends AbstractCodec<PgMultirange<?>> {
        private final Codec<?> element;

        MultirangeCodec(int oid, Codec<?> element) {
            super(multirangeClass(), oid);
            this.element = element;
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected String encodeAsText(PgMultirange<?> value, CodecContext context) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Object range : value.ranges()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(RangeCodec.render(element, (PgRange) range, context));
            }
            return sb.append('}').toString();
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected PgMultirange decodeText(String text, CodecContext context) {
            String trimmed = text.trim();
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                throw new PgException("malformed multirange value: " + text);
            }
            String inner = trimmed.substring(1, trimmed.length() - 1).trim();
            List<PgRange> ranges = new ArrayList<>();
            if (!inner.isEmpty()) {
                for (String rangeText : splitRanges(inner)) {
                    ranges.add(RangeCodec.parse(element, rangeText.trim(), context));
                }
            }
            return new PgMultirange(List.copyOf(ranges));
        }

        /** Splits a multirange body into its component range literals, respecting brackets and quotes. */
        private static List<String> splitRanges(String inner) {
            List<String> ranges = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            int depth = 0;
            boolean quoted = false;
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (quoted) {
                    current.append(c);
                    if (c == '\\' && i + 1 < inner.length()) {
                        current.append(inner.charAt(++i));
                    } else if (c == '"') {
                        quoted = false;
                    }
                    continue;
                }
                switch (c) {
                    case '"' -> {
                        quoted = true;
                        current.append(c);
                    }
                    case '[', '(' -> {
                        depth++;
                        current.append(c);
                    }
                    case ']', ')' -> {
                        depth--;
                        current.append(c);
                    }
                    case ',' -> {
                        if (depth == 0) {
                            ranges.add(current.toString());
                            current.setLength(0);
                        } else {
                            current.append(c);
                        }
                    }
                    default -> current.append(c);
                }
            }
            if (current.length() > 0) {
                ranges.add(current.toString());
            }
            return ranges;
        }
    }
}
