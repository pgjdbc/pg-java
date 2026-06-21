package com.jackdb.pgjava.core.codec;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgMultirange;
import com.jackdb.pgjava.core.PgRange;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.util.ArrayList;
import java.util.List;

/**
 * Range and multirange codecs (C10.10). Each codec captures the element ("subtype") codec at
 * registration and decodes the server's text format: {@code [lower,upper)} with inclusive/exclusive
 * bounds, an empty bound for an infinite side, {@code empty} for the empty range, and
 * {@code {r1,r2,...}} for a multirange (PG14+). Bounds that the server quoted are unquoted before
 * the element codec sees them. Text is the conservative format for these complex types (ADR-0011).
 */
final class RangeCodecs {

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
        Codec<?> element = registry.forOid(elementOid);
        registry.register(new RangeCodec(rangeOid, element));
        registry.register(new MultirangeCodec(multirangeOid, element));
    }

    /** Decodes a wire bound (already unquoted) into an element value via the element codec. */
    private static Object decodeBound(Codec<?> element, String bound, CodecContext context) {
        byte[] bytes = bound.getBytes(context.encoding());
        return element.decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    static final class RangeCodec extends AbstractCodec<PgRange> {
        private final Codec<?> element;

        RangeCodec(int oid, Codec<?> element) {
            super(PgRange.class, oid);
            this.element = element;
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected PgRange decodeText(String text, CodecContext context) {
            return parse(element, text.trim(), context);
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

    static final class MultirangeCodec extends AbstractCodec<PgMultirange> {
        private final Codec<?> element;

        MultirangeCodec(int oid, Codec<?> element) {
            super(PgMultirange.class, oid);
            this.element = element;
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
