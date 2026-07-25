package org.postgresql.client.core.codec;

import java.math.BigDecimal;
import java.util.UUID;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * Built-in codecs for uuid, json/jsonb, the network address types, and the remaining scalars
 * xml, money, and bit/varbit (ADR-0011, C10.6 and C10.7).
 *
 * <p>uuid decodes to {@link java.util.UUID}. json/jsonb, the network addresses, xml, and bit
 * strings are exposed as their raw server text (a JSON-binding side module is an open question,
 * not core). money decodes to a {@link BigDecimal} on a best-effort basis (the server's money
 * text format depends on {@code lc_monetary}; the default C/POSIX locale is assumed).
 */
final class MiscCodecs {

    private MiscCodecs() {}

    static void register(CodecRegistry registry) {
        registry.register(new UuidCodec());
        registry.register(new StringPassthroughCodec(Oids.JSON, Oids.JSONB));
        registry.register(new StringPassthroughCodec(Oids.INET, Oids.CIDR, Oids.MACADDR, Oids.MACADDR8));
        registry.register(new StringPassthroughCodec(Oids.XML));
        // bit/varbit text format is a run of '0'/'1' characters; exposed as that string.
        registry.register(new StringPassthroughCodec(Oids.BIT, Oids.VARBIT));
        registry.register(new MoneyCodec());
    }

    static final class UuidCodec extends AbstractCodec<UUID> {
        UuidCodec() {
            super(UUID.class, Oids.UUID);
        }

        @Override
        protected UUID decodeText(String text, CodecContext context) {
            return UUID.fromString(text);
        }

        @Override
        protected UUID decodeBinary(ByteSlice value, CodecContext context) {
            // uuid binary form is 16 raw bytes: the high 8 (big-endian) then the low 8.
            requireBinaryLength(value, 16);
            long msb = 0;
            long lsb = 0;
            for (int i = 0; i < 8; i++) {
                msb = (msb << 8) | (value.at(i) & 0xFF);
                lsb = (lsb << 8) | (value.at(i + 8) & 0xFF);
            }
            return new UUID(msb, lsb);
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
        public void encodeBinaryTo(PgWriteBuffer buf, UUID value, CodecContext context) {
            // The inverse of decodeBinary: the 16 raw bytes, high 8 big-endian then low 8. Binding
            // a uuid parameter in binary avoids the 36-char text form and its parse (N5.7).
            writeBinaryInt64(buf, value.getMostSignificantBits());
            writeBinaryInt64(buf, value.getLeastSignificantBits());
        }
    }

    /** Exposes a type's value as its raw server text (json/jsonb, network addresses, xml, bit). */
    static final class StringPassthroughCodec extends AbstractCodec<String> {
        StringPassthroughCodec(int... oids) {
            super(String.class, oids);
        }

        @Override
        protected String decodeText(String text, CodecContext context) {
            return text;
        }
    }

    /**
     * Decodes the {@code money} type to a {@link BigDecimal} (C10.7). The server text is
     * locale-formatted ({@code lc_monetary}); this assumes the default C/POSIX locale and strips
     * the currency symbol and grouping, treating a leading {@code -} or surrounding parentheses as
     * negative. Encodes back to a plain decimal string the server accepts for {@code money}.
     */
    static final class MoneyCodec extends AbstractCodec<BigDecimal> {
        MoneyCodec() {
            super(BigDecimal.class, Oids.MONEY);
        }

        @Override
        protected BigDecimal decodeText(String text, CodecContext context) {
            boolean negative = text.indexOf('(') >= 0 || text.trim().startsWith("-");
            StringBuilder digits = new StringBuilder(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if ((c >= '0' && c <= '9') || c == '.') {
                    digits.append(c);
                }
            }
            if (digits.length() == 0) {
                throw new PgException("cannot decode value as money: " + text);
            }
            BigDecimal value = new BigDecimal(digits.toString());
            return negative ? value.negate() : value;
        }

        @Override
        protected String encodeAsText(BigDecimal value, CodecContext context) {
            return value.toPlainString();
        }
    }
}
