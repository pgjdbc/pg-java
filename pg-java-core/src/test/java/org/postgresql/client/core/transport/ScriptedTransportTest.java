package org.postgresql.client.core.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ScriptedTransportTest {

    @Test
    void readsEnqueuedInboundBytes() {
        ScriptedTransport transport = new ScriptedTransport().enqueueInbound(new byte[] {1, 2, 3, 4});
        byte[] buf = new byte[10];
        int n = transport.read(buf, 0, buf.length);
        assertEquals(4, n);
        assertArrayEquals(new byte[] {1, 2, 3, 4}, java.util.Arrays.copyOf(buf, 4));
        assertEquals(-1, transport.read(buf, 0, buf.length)); // exhausted
    }

    @Test
    void maxReadChunkFragmentsReads() {
        ScriptedTransport transport =
                new ScriptedTransport().maxReadChunk(2).enqueueInbound(new byte[] {1, 2, 3, 4, 5});
        byte[] buf = new byte[10];
        assertEquals(2, transport.read(buf, 0, buf.length));
        assertEquals(2, transport.read(buf, 0, buf.length));
        assertEquals(1, transport.read(buf, 0, buf.length));
        assertEquals(-1, transport.read(buf, 0, buf.length));
    }

    @Test
    void capturesWrittenBytes() {
        ScriptedTransport transport = new ScriptedTransport();
        transport.write(new byte[] {'Q', 0, 0, 0, 5});
        transport.write(new byte[] {'X'}, 0, 1);
        assertArrayEquals(new byte[] {'Q', 0, 0, 0, 5, 'X'}, transport.writtenBytes());
    }

    @Test
    void enqueueAfterPartialReadAppendsToRemaining() {
        ScriptedTransport transport = new ScriptedTransport().enqueueInbound(new byte[] {1, 2});
        byte[] buf = new byte[1];
        assertEquals(1, transport.read(buf, 0, 1)); // reads byte 1
        transport.enqueueInbound(new byte[] {3, 4});
        assertArrayEquals(new byte[] {2, 3, 4}, transport.remainingInbound());
    }

    @Test
    void closePreventsFurtherIo() {
        ScriptedTransport transport = new ScriptedTransport().enqueueInbound(new byte[] {1});
        assertTrue(transport.isOpen());
        transport.close();
        assertFalse(transport.isOpen());
        assertThrows(IllegalStateException.class, () -> transport.read(new byte[1], 0, 1));
        assertThrows(IllegalStateException.class, () -> transport.write(new byte[] {1}));
    }

    @Test
    void clearWrittenResetsCapture() {
        ScriptedTransport transport = new ScriptedTransport();
        transport.write(new byte[] {1, 2});
        transport.clearWritten();
        transport.write(new byte[] {3});
        assertArrayEquals(new byte[] {3}, transport.writtenBytes());
    }
}
