package org.postgresql.client.core.codec;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.function.Function;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.internal.jdbc.PgBooleans;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * The core scalar value codecs (ADR-0011): bool, the integer family (int2/int4/int8, oid),
 * floating point (float4/float8, with NaN/Infinity), arbitrary-precision numeric, the text
 * family, and bytea. All decode the server's text format (the simple-query path); binary
 * decoding arrives with the extended protocol (Phase 11).
 */
final class ScalarCodecs {

    private ScalarCodecs() {}

    static void register(CodecRegistry registry) {
        registry.register(new BoolCodec());
        registry.register(new Int2Codec());
        registry.register(new Int4Codec());
        registry.register(new Int8Codec());
        // After Int8Codec: registration is putIfAbsent by Java type, so Int8Codec stays the
        // by-type codec for Long and bound Long parameters keep declaring int8, not oid.
        registry.register(new OidCodec());
        registry.register(new Float4Codec());
        registry.register(new Float8Codec());
        registry.register(new NumericCodec());
        registry.register(new TextCodec());
        registry.register(new ByteaCodec());
    }

    /** Parses text into a value, mapping a format error to a clear PgException. */
    private static <T> T parse(String typeName, String text, Function<String, T> parser) {
        try {
            return parser.apply(text.trim());
        } catch (NumberFormatException e) {
            throw new PgException("cannot decode value as " + typeName + ": " + text, e);
        }
    }

    static final class BoolCodec extends AbstractCodec<Boolean> {
        BoolCodec() {
            super(Boolean.class, Oids.BOOL);
        }

        @Override
        protected Boolean decodeText(String text, CodecContext context) {
            Boolean parsed = PgBooleans.parseOrNull(text);
            if (parsed == null) {
                throw new PgException("cannot decode value as bool: " + text);
            }
            return parsed;
        }

        @Override
        protected Boolean decodeBinary(ByteSlice value, CodecContext context) {
            requireBinaryLength(value, 1);
            return value.at(0) != 0;
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            // getString parity across wire formats (N1.21): a binary bool renders as the text
            // wire form "t"/"f", not Boolean.toString()'s "true"/"false".
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context);
            }
            return decodeBinary(value, context) ? "t" : "f";
        }

        @Override
        protected String encodeAsText(Boolean value, CodecContext context) {
            return value ? "t" : "f";
        }

        @Override
        public void encodeTextTo(PgWriteBuffer buf, Boolean value, CodecContext context) {
            buf.writeByte(value ? 't' : 'f');
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, Boolean value, CodecContext context) {
            buf.writeByte(value ? 1 : 0);
        }
    }

    static final class Int2Codec extends AbstractCodec<Short> {
        Int2Codec() {
            super(Short.class, Oids.INT2);
        }

        @Override
        protected Short decodeText(String text, CodecContext context) {
            return parse("int2", text, Short::valueOf);
        }

        @Override
        protected Short decodeBinary(ByteSlice value, CodecContext context) {
            return binaryInt16(value);
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public void encodeTextTo(PgWriteBuffer buf, Short value, CodecContext context) {
            writeAsciiDecimal(buf, value.longValue());
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, Short value, CodecContext context) {
            writeBinaryInt16(buf, value);
        }
    }

    static final class Int4Codec extends AbstractCodec<Integer> {
        Int4Codec() {
            super(Integer.class, Oids.INT4);
        }

        @Override
        protected Integer decodeText(String text, CodecContext context) {
            return parse("int4", text, Integer::valueOf);
        }

        @Override
        protected Integer decodeBinary(ByteSlice value, CodecContext context) {
            return binaryInt32(value);
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public void encodeTextTo(PgWriteBuffer buf, Integer value, CodecContext context) {
            writeAsciiDecimal(buf, value.longValue());
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, Integer value, CodecContext context) {
            writeBinaryInt32(buf, value);
        }
    }

    static final class Int8Codec extends AbstractCodec<Long> {
        Int8Codec() {
            super(Long.class, Oids.INT8);
        }

        @Override
        protected Long decodeText(String text, CodecContext context) {
            return parse("int8", text, Long::valueOf);
        }

        @Override
        protected Long decodeBinary(ByteSlice value, CodecContext context) {
            return binaryInt64(value);
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public void encodeTextTo(PgWriteBuffer buf, Long value, CodecContext context) {
            writeAsciiDecimal(buf, value);
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, Long value, CodecContext context) {
            writeBinaryInt64(buf, value);
        }
    }

    /**
     * {@code oid} is an unsigned 32-bit integer on the wire -- 4 bytes in binary, not int8's 8
     * (analysis-004 F9) -- decoded to {@link Long} to cover the full unsigned range. Int8Codec
     * stays the by-type codec for Long, so bound Long parameters still declare int8.
     */
    static final class OidCodec extends AbstractCodec<Long> {
        OidCodec() {
            super(Long.class, Oids.OID);
        }

        @Override
        protected Long decodeText(String text, CodecContext context) {
            return parse("oid", text, Long::valueOf);
        }

        @Override
        protected Long decodeBinary(ByteSlice value, CodecContext context) {
            return Integer.toUnsignedLong(binaryInt32(value));
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public void encodeTextTo(PgWriteBuffer buf, Long value, CodecContext context) {
            writeAsciiDecimal(buf, value);
        }
    }

    static final class Float4Codec extends AbstractCodec<Float> {
        Float4Codec() {
            super(Float.class, Oids.FLOAT4);
        }

        @Override
        protected Float decodeText(String text, CodecContext context) {
            // Float.valueOf accepts "NaN", "Infinity", and "-Infinity" as PostgreSQL emits them.
            return parse("float4", text, Float::valueOf);
        }

        @Override
        protected Float decodeBinary(ByteSlice value, CodecContext context) {
            return Float.intBitsToFloat(binaryInt32(value));
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, Float value, CodecContext context) {
            writeBinaryInt32(buf, Float.floatToIntBits(value));
        }
    }

    static final class Float8Codec extends AbstractCodec<Double> {
        Float8Codec() {
            super(Double.class, Oids.FLOAT8);
        }

        @Override
        protected Double decodeText(String text, CodecContext context) {
            return parse("float8", text, Double::valueOf);
        }

        @Override
        protected Double decodeBinary(ByteSlice value, CodecContext context) {
            return Double.longBitsToDouble(binaryInt64(value));
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, Double value, CodecContext context) {
            writeBinaryInt64(buf, Double.doubleToLongBits(value));
        }
    }

    static final class NumericCodec extends AbstractCodec<BigDecimal> {
        // Binary numeric header field offsets and the sign words (postgres.h NUMERIC_*).
        private static final int NUMERIC_POS = 0x0000;
        private static final int NUMERIC_NEG = 0x4000;
        private static final int NUMERIC_NAN = 0xC000;
        private static final int NUMERIC_PINF = 0xD000; // +Infinity (PG14+)
        private static final int NUMERIC_NINF = 0xF000; // -Infinity (PG14+)
        private static final int NBASE = 10000; // base-10000 digits, 4 decimal places each

        /** PostgreSQL's NUMERIC_DSCALE_MAX: the most fractional digits a numeric can carry. */
        private static final int MAX_DSCALE = 0x3FFF;

        /** Integer digits a numeric can carry: 4 per base-10000 group, weight at most int16 max. */
        private static final long MAX_INTEGER_DIGITS = 4L * (Short.MAX_VALUE + 1);

        /**
         * Refuses what the server could not store, before any work proportional to the exponent:
         * the binary form would otherwise wrap weight or dscale to 16 bits and store another value.
         */
        private static void checkRange(BigDecimal value) {
            if (value.scale() > MAX_DSCALE) {
                throw new PgException("numeric value has more than " + MAX_DSCALE + " fractional digits");
            }
            if (value.signum() != 0 && (long) value.precision() - value.scale() > MAX_INTEGER_DIGITS) {
                throw new PgException("numeric value has more than " + MAX_INTEGER_DIGITS + " integer digits");
            }
        }

        NumericCodec() {
            super(BigDecimal.class, Oids.NUMERIC);
        }

        @Override
        protected BigDecimal decodeText(String text, CodecContext context) {
            String trimmed = text.trim();
            if (trimmed.equalsIgnoreCase("NaN")
                    || trimmed.equalsIgnoreCase("Infinity")
                    || trimmed.equalsIgnoreCase("-Infinity")) {
                // BigDecimal has no non-finite representation; surface a clear error.
                throw new PgException("numeric value " + trimmed + " has no BigDecimal representation");
            }
            return parse("numeric", trimmed, BigDecimal::new);
        }

        /**
         * Decodes the PostgreSQL binary numeric form: {@code int16 ndigits, int16 weight, uint16 sign,
         * uint16 dscale}, then {@code ndigits} base-10000 digits (int16 each, most significant first).
         * The value is {@code sign * (digits as a base-10000 integer) * 10000^(weight-ndigits+1)},
         * displayed at {@code dscale} decimal places. NaN/Infinity have no {@link BigDecimal} form and
         * throw, matching {@link #decodeText}.
         */
        @Override
        protected BigDecimal decodeBinary(ByteSlice value, CodecContext context) {
            if (value.length() < 8) {
                throw new PgException("binary numeric header truncated: " + value.length() + " bytes");
            }
            int ndigits = binaryInt16At(value, 0);
            int weight = binaryInt16At(value, 2);
            int sign = binaryUInt16At(value, 4);
            int dscale = binaryUInt16At(value, 6);
            if (sign == NUMERIC_NAN || sign == NUMERIC_PINF || sign == NUMERIC_NINF) {
                String name = sign == NUMERIC_NAN ? "NaN" : sign == NUMERIC_PINF ? "Infinity" : "-Infinity";
                throw new PgException("numeric value " + name + " has no BigDecimal representation");
            }
            if (sign != NUMERIC_POS && sign != NUMERIC_NEG) {
                throw new PgException("invalid binary numeric sign 0x" + Integer.toHexString(sign));
            }
            if (value.length() != 8 + ndigits * 2) {
                throw new PgException(
                        "binary numeric length mismatch: " + value.length() + " bytes for " + ndigits + " digits");
            }
            // Assemble the digits into an unscaled integer. Up to four base-10000 digits (10000^4 < 2^63)
            // fit in a long, which covers the common case with no BigInteger churn; wider values fall
            // back to BigInteger.
            BigInteger unscaled;
            if (ndigits <= 4) {
                long acc = 0;
                for (int i = 0; i < ndigits; i++) {
                    acc = acc * NBASE + binaryUInt16At(value, 8 + i * 2);
                }
                unscaled = BigInteger.valueOf(acc);
            } else {
                BigInteger base = BigInteger.valueOf(NBASE);
                unscaled = BigInteger.ZERO;
                for (int i = 0; i < ndigits; i++) {
                    unscaled = unscaled.multiply(base).add(BigInteger.valueOf(binaryUInt16At(value, 8 + i * 2)));
                }
            }
            if (sign == NUMERIC_NEG) {
                unscaled = unscaled.negate();
            }
            // value = unscaled * 10^(4*(weight-ndigits+1)); as BigDecimal that is a scale of
            // 4*(ndigits-1-weight). Then normalize to the server's display scale (the dropped base-10000
            // padding digits are always zero for a well-formed numeric, so no rounding is needed).
            BigDecimal result = new BigDecimal(unscaled, 4 * (ndigits - 1 - weight));
            try {
                return result.setScale(dscale, java.math.RoundingMode.UNNECESSARY);
            } catch (ArithmeticException e) {
                // Malformed server bytes: the digits carry more precision than the declared display
                // scale. Decoders never crash on untrusted input with a non-driver exception type
                // (guiding principle 7), so surface it as a PgException, not ArithmeticException.
                throw new PgException(
                        "malformed binary numeric: digits exceed the declared display scale " + dscale, e);
            }
        }

        @Override
        protected String encodeAsText(BigDecimal value, CodecContext context) {
            checkRange(value);
            return value.toPlainString();
        }

        /**
         * getString must succeed for NaN/Infinity even though {@link #decode} throws (they have no
         * BigDecimal form). Render the PostgreSQL text token directly -- from the wire text, or from
         * the binary sign word -- and only decode for a finite value (analysis-013 F2).
         */
        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context).trim();
            }
            if (value.length() >= 6) {
                int sign = binaryUInt16At(value, 4);
                if (sign == NUMERIC_NAN) {
                    return "NaN";
                }
                if (sign == NUMERIC_PINF) {
                    return "Infinity";
                }
                if (sign == NUMERIC_NINF) {
                    return "-Infinity";
                }
            }
            // toPlainString: BigDecimal.toString() renders tiny fractions in E-notation
            // (1E-7) where PostgreSQL prints plain digits (0.0000001) -- N1.21 parity.
            return decodeBinary(value, context).toPlainString();
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        /**
         * Encodes the exact inverse of {@link #decodeBinary}: the base-10000 wire form (N5.7). The
         * value is split into base-10000 groups aligned on a 4-decimal-digit boundary at the point,
         * then trimmed to the canonical shape the server emits (no leading or trailing zero groups;
         * the display scale is carried in {@code dscale}, not padding digits). Round-trips through
         * {@link #decodeBinary} and is accepted by {@code numeric_recv}. {@code encodeAsText}
         * ({@code toPlainString}) stays for {@code getString} and the by-value {@code encodeText}.
         */
        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, BigDecimal value, CodecContext context) {
            checkRange(value);
            int dscale = Math.max(0, value.scale());
            if (value.signum() == 0) {
                buf.writeShort(0); // ndigits
                buf.writeShort(0); // weight
                buf.writeShort(NUMERIC_POS);
                buf.writeShort(dscale);
                return;
            }
            int sign = value.signum() < 0 ? NUMERIC_NEG : NUMERIC_POS;
            BigDecimal abs = value.abs();

            // The unscaled non-negative integer whose low `fracGroups` base-10000 groups are the
            // fraction: pad the fractional decimal digits up to a multiple of four so the point
            // falls on a group boundary.
            int scale = abs.scale();
            BigInteger unscaled;
            int fracGroups;
            if (scale <= 0) {
                unscaled = abs.toBigInteger(); // an integer (possibly with trailing zeros)
                fracGroups = 0;
            } else {
                int pad = (4 - scale % 4) % 4;
                unscaled = abs.unscaledValue().multiply(BigInteger.TEN.pow(pad));
                fracGroups = (scale + pad) / 4;
            }

            // Split into base-10000 groups, least significant first.
            BigInteger base = BigInteger.valueOf(NBASE);
            int[] groups = new int[unscaled.bitLength() / 13 + 2]; // >= digit count; 10000 > 2^13
            int count = 0;
            while (unscaled.signum() != 0) {
                BigInteger[] qr = unscaled.divideAndRemainder(base);
                groups[count++] = qr[1].intValue();
                unscaled = qr[0];
            }

            // Trim leading (most-significant) and trailing (least-significant) all-zero groups: the
            // canonical form the server sends. weight is the base-10000 exponent of the top group.
            int hi = count - 1;
            while (hi >= 0 && groups[hi] == 0) {
                hi--;
            }
            int lo = 0;
            while (lo <= hi && groups[lo] == 0) {
                lo++;
            }
            int weight = hi - fracGroups;
            int ndigits = hi - lo + 1;

            buf.writeShort(ndigits);
            buf.writeShort(weight);
            buf.writeShort(sign);
            buf.writeShort(dscale);
            for (int i = hi; i >= lo; i--) {
                buf.writeShort(groups[i]);
            }
        }
    }

    static final class TextCodec extends AbstractCodec<String> {
        TextCodec() {
            super(String.class, Oids.TEXT, Oids.VARCHAR, Oids.BPCHAR, Oids.NAME, Oids.CHAR, Oids.UNKNOWN);
        }

        @Override
        protected String decodeText(String text, CodecContext context) {
            return text;
        }

        @Override
        protected String decodeBinary(ByteSlice value, CodecContext context) {
            // The binary wire form of the text types is the same bytes as the text form.
            return asText(value, context);
        }
    }

    static final class ByteaCodec extends AbstractCodec<byte[]> {
        ByteaCodec() {
            super(byte[].class, Oids.BYTEA);
        }

        @Override
        protected byte[] decodeText(String text, CodecContext context) {
            if (text.startsWith("\\x")) {
                return decodeHex(text, 2);
            }
            return decodeEscape(text);
        }

        @Override
        protected byte[] decodeBinary(ByteSlice value, CodecContext context) {
            return value.toByteArray(); // the binary wire form is the raw bytes
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        protected String encodeAsText(byte[] value, CodecContext context) {
            StringBuilder out = new StringBuilder(2 + value.length * 2);
            out.append("\\x");
            for (byte b : value) {
                out.append(HEX[(b >> 4) & 0xF]).append(HEX[b & 0xF]);
            }
            return out.toString();
        }

        private static byte[] decodeHex(String text, int start) {
            int digits = text.length() - start;
            if ((digits & 1) != 0) {
                throw new PgException("bytea hex value has an odd number of digits");
            }
            byte[] out = new byte[digits / 2];
            for (int i = 0; i < out.length; i++) {
                int hi = hexValue(text.charAt(start + i * 2));
                int lo = hexValue(text.charAt(start + i * 2 + 1));
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }

        /** Decodes the legacy {@code bytea_output=escape} format (octal escapes). */
        private static byte[] decodeEscape(String text) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(text.length());
            for (int i = 0; i < text.length(); ) {
                char c = text.charAt(i);
                if (c == '\\' && i + 1 < text.length()) {
                    char next = text.charAt(i + 1);
                    if (next == '\\') {
                        out.write('\\');
                        i += 2;
                    } else if (i + 4 <= text.length() && isOctal(next)) {
                        int value = Integer.parseInt(text.substring(i + 1, i + 4), 8);
                        out.write(value & 0xFF);
                        i += 4;
                    } else {
                        out.write(c);
                        i++;
                    }
                } else {
                    out.write(c);
                    i++;
                }
            }
            return out.toByteArray();
        }

        private static boolean isOctal(char c) {
            return c >= '0' && c <= '7';
        }

        private static int hexValue(char c) {
            int v = Character.digit(c, 16);
            if (v < 0) {
                throw new PgException("invalid bytea hex digit: " + c);
            }
            return v;
        }

        private static final char[] HEX = "0123456789abcdef".toCharArray();
    }
}
