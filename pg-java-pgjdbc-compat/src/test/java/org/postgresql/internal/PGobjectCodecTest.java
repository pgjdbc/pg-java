package org.postgresql.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jackdb.pgjava.core.Oids;
import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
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
}
