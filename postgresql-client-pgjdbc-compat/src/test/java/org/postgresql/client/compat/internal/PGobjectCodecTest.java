package org.postgresql.client.compat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.Oids;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.geometric.PGbox;
import org.postgresql.geometric.PGpoint;
import org.postgresql.util.PGInterval;

/** Pins that {@link PGobjectCodec} decodes a PostgreSQL type's text form into its org.postgresql.* value. */
class PGobjectCodecTest {

    private static PGInterval decode(String serverText) {
        byte[] bytes = serverText.getBytes(StandardCharsets.UTF_8);
        return new PGobjectCodec<>(PGInterval.class, Oids.INTERVAL, PGInterval::new)
                .decode(new ByteSlice(bytes, 0, bytes.length), ProtocolConstants.FORMAT_TEXT, CodecContext.defaults());
    }

    @Test
    void decodesIntervalFromServerPostgresStyleText() {
        // The default IntervalStyle output getObject sees on an interval column.
        PGInterval iv = decode("1 year 2 mons 3 days 04:05:06");
        assertEquals(1, iv.getYears());
        assertEquals(2, iv.getMonths());
        assertEquals(3, iv.getDays());
        assertEquals(4, iv.getHours());
        assertEquals(5, iv.getMinutes());
        assertEquals(6.0, iv.getSeconds(), 1e-9);
    }

    @Test
    void encodesIntervalBackToItsTextValue() {
        PGInterval iv = new PGInterval(1, 2, 3, 4, 5, 6);
        byte[] encoded = new PGobjectCodec<>(PGInterval.class, Oids.INTERVAL, PGInterval::new)
                .encodeText(iv, CodecContext.defaults());
        assertEquals(iv.getValue(), new String(encoded, StandardCharsets.UTF_8));
    }

    @Test
    void decodesGeometricFromServerText() {
        byte[] point = "(1,2)".getBytes(StandardCharsets.UTF_8);
        PGpoint p = new PGobjectCodec<>(PGpoint.class, Oids.POINT, PGpoint::new)
                .decode(new ByteSlice(point, 0, point.length), ProtocolConstants.FORMAT_TEXT, CodecContext.defaults());
        assertEquals(1.0, p.x, 1e-9);
        assertEquals(2.0, p.y, 1e-9);

        byte[] box = "(3,4),(1,2)".getBytes(StandardCharsets.UTF_8);
        PGbox b = new PGobjectCodec<>(PGbox.class, Oids.BOX, PGbox::new)
                .decode(new ByteSlice(box, 0, box.length), ProtocolConstants.FORMAT_TEXT, CodecContext.defaults());
        assertEquals(3.0, b.point[0].x, 1e-9);
        assertEquals(4.0, b.point[0].y, 1e-9);
        assertEquals(1.0, b.point[1].x, 1e-9);
        assertEquals(2.0, b.point[1].y, 1e-9);
    }
}
