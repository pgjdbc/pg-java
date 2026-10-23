package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;

/**
 * Value bytes come from the server; a decoder that rejects them must say so as a PgException
 * (ADR-0007), not leak the JDK parser's own exception type.
 */
class MalformedServerValueTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();
    private final CodecContext context = CodecContext.defaults();

    private void assertTextRejected(int oid, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertThrows(
                PgException.class,
                () -> registry.forOid(oid)
                        .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, context),
                text);
    }

    private void assertBinaryRejected(int oid, byte[] bytes) {
        assertThrows(PgException.class, () -> registry.forOid(oid)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_BINARY, context));
    }

    @Test
    void malformedTextValues() {
        assertTextRejected(Oids.UUID, "zz");
        assertTextRejected(Oids.MONEY, "1.2.3");
        assertTextRejected(Oids.TIMETZ, "12:00:00+");
        assertTextRejected(Oids.TIMETZ, "12:00:00+ab");
        assertTextRejected(Oids.DATE, "2020-13-45");
        assertTextRejected(Oids.DATE, "garbage");
    }

    @Test
    void malformedBinaryValues() {
        assertBinaryRejected(Oids.TIME, ByteBuffer.allocate(8).putLong(-1).array());
        // An int4[] header cut off after the element type.
        assertBinaryRejected(
                Oids.INT4_ARRAY,
                ByteBuffer.allocate(12).putInt(1).putInt(0).putInt(Oids.INT4).array());
    }
}
