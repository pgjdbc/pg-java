package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

class ExtendedProtocolEncodersTest {

    private static Frame readTyped(byte[] bytes) {
        FrameReader reader = new FrameReader();
        reader.feed(bytes);
        return reader.nextTypedFrame();
    }

    @Test
    void parseEncodesNameSqlAndParamTypes() {
        Parse parse = new Parse("stmt1", "SELECT $1::int4 + $2", new int[] {Oids.INT4, Oids.INT4});
        Frame frame = readTyped(parse.toByteArray());
        assertEquals(MessageType.Frontend.PARSE, frame.type());

        PgReadBuffer p = frame.payloadReader();
        assertEquals("stmt1", p.readCString());
        assertEquals("SELECT $1::int4 + $2", p.readCString());
        assertEquals(2, p.readUnsignedShort());
        assertEquals(Oids.INT4, p.readInt());
        assertEquals(Oids.INT4, p.readInt());
        assertFalse(p.hasRemaining());
    }

    @Test
    void bindEncodesFormatsValuesAndResultFormats() {
        byte[] v1 = {0, 0, 0, 42};
        Bind bind = new Bind(
                "portal1", "stmt1", new int[] {ProtocolConstants.FORMAT_BINARY}, new byte[][] {v1, null}, new int[] {
                    ProtocolConstants.FORMAT_BINARY
                });

        PgReadBuffer p = readTyped(bind.toByteArray()).payloadReader();
        assertEquals("portal1", p.readCString());
        assertEquals("stmt1", p.readCString());

        assertEquals(1, p.readUnsignedShort()); // param format count
        assertEquals(ProtocolConstants.FORMAT_BINARY, p.readUnsignedShort());

        assertEquals(2, p.readUnsignedShort()); // param value count
        assertEquals(4, p.readInt());
        assertArrayEquals(v1, p.readBytes(4));
        assertEquals(-1, p.readInt()); // NULL parameter

        assertEquals(1, p.readUnsignedShort()); // result format count
        assertEquals(ProtocolConstants.FORMAT_BINARY, p.readUnsignedShort());
        assertFalse(p.hasRemaining());
    }

    @Test
    void describeStatementAndPortal() {
        PgReadBuffer stmt = readTyped(Describe.statement("s").toByteArray()).payloadReader();
        assertEquals((byte) 'S', stmt.readByte());
        assertEquals("s", stmt.readCString());

        PgReadBuffer portal = readTyped(Describe.portal("").toByteArray()).payloadReader();
        assertEquals((byte) 'P', portal.readByte());
        assertEquals("", portal.readCString());
    }

    @Test
    void executeEncodesPortalAndMaxRows() {
        PgReadBuffer p = readTyped(new Execute("portal1", 100).toByteArray()).payloadReader();
        assertEquals("portal1", p.readCString());
        assertEquals(100, p.readInt());

        PgReadBuffer unlimited = readTyped(Execute.unlimited("").toByteArray()).payloadReader();
        assertEquals("", unlimited.readCString());
        assertEquals(0, unlimited.readInt());
    }

    @Test
    void unnamedPortalFactoriesReturnCachedSingletons() {
        // The empty-name (unnamed-portal) case is the hot path and must reuse the cached record;
        // non-empty names still allocate a fresh, equal record.
        assertSame(Describe.UNNAMED_PORTAL, Describe.portal(""));
        assertNotSame(Describe.UNNAMED_PORTAL, Describe.portal("p"));
        assertEquals(new Describe(StatementOrPortal.PORTAL, "p"), Describe.portal("p"));

        assertSame(Execute.UNNAMED_UNLIMITED, Execute.unlimited(""));
        assertNotSame(Execute.UNNAMED_UNLIMITED, Execute.unlimited("p"));
        assertEquals(new Execute("p", 0), Execute.unlimited("p"));
    }

    @Test
    void cachedSingletonsEncodeLikeTheirRecords() {
        assertArrayEquals(
                new Describe(StatementOrPortal.PORTAL, "").toByteArray(), Describe.UNNAMED_PORTAL.toByteArray());
        assertArrayEquals(new Execute("", 0).toByteArray(), Execute.UNNAMED_UNLIMITED.toByteArray());
    }

    @Test
    void closeStatementAndPortal() {
        Frame frame = readTyped(Close.statement("s").toByteArray());
        assertEquals(MessageType.Frontend.CLOSE, frame.type());
        PgReadBuffer p = frame.payloadReader();
        assertEquals((byte) 'S', p.readByte());
        assertEquals("s", p.readCString());
    }

    @Test
    void syncAndFlushAreEmptyBodied() {
        Frame sync = readTyped(Sync.instance().toByteArray());
        assertEquals(MessageType.Frontend.SYNC, sync.type());
        assertEquals(0, sync.payloadLength());

        Frame flush = readTyped(Flush.instance().toByteArray());
        assertEquals(MessageType.Frontend.FLUSH, flush.type());
        assertEquals(0, flush.payloadLength());
    }
}
