package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

class MiscCodecsTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private Object decode(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context);
    }

    @Test
    void decodesXmlAsText() {
        assertEquals("<a>1</a>", decode(Oids.XML, "<a>1</a>"));
    }

    @Test
    void decodesBitStringsAsText() {
        assertEquals("101", decode(Oids.BIT, "101"));
        assertEquals("1101", decode(Oids.VARBIT, "1101"));
    }

    @Test
    void decodesMoney() {
        assertEquals(new BigDecimal("1234.56"), decode(Oids.MONEY, "$1,234.56"));
        assertEquals(new BigDecimal("-12.34"), decode(Oids.MONEY, "-$12.34"));
        assertEquals(new BigDecimal("-99.00"), decode(Oids.MONEY, "($99.00)"));
    }
}
