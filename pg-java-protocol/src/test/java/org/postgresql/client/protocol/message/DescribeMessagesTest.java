package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class DescribeMessagesTest {

    private static void writeField(
            PgWriteBuffer buf,
            String name,
            int tableOid,
            int attnum,
            int typeOid,
            int typeSize,
            int typeMod,
            int format) {
        buf.writeCString(name);
        buf.writeInt(tableOid);
        buf.writeShort(attnum);
        buf.writeInt(typeOid);
        buf.writeShort(typeSize);
        buf.writeInt(typeMod);
        buf.writeShort(format);
    }

    @Test
    void rowDescriptionDecodesFields() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(2); // field count
        writeField(buf, "id", 16384, 1, Oids.INT4, 4, -1, ProtocolConstants.FORMAT_BINARY);
        writeField(buf, "name", 16384, 2, Oids.VARCHAR, -1, 259, ProtocolConstants.FORMAT_TEXT);

        RowDescription rd = RowDescription.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(2, rd.fieldCount());

        FieldDescription id = rd.fields().get(0);
        assertEquals("id", id.name());
        assertEquals(16384, id.tableOid());
        assertEquals(1, id.columnAttributeNumber());
        assertEquals(Oids.INT4, id.typeOid());
        assertEquals(4, id.typeSize());
        assertEquals(-1, id.typeModifier());
        assertEquals(ProtocolConstants.FORMAT_BINARY, id.formatCode());

        FieldDescription name = rd.fields().get(1);
        assertEquals("name", name.name());
        assertEquals(Oids.VARCHAR, name.typeOid());
        assertEquals(-1, name.typeSize()); // varlena: negative typlen preserved
        assertEquals(259, name.typeModifier());
        assertEquals(ProtocolConstants.FORMAT_TEXT, name.formatCode());
    }

    @Test
    void rowDescriptionDecodesEmpty() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(0);
        RowDescription rd = RowDescription.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(0, rd.fieldCount());
        assertEquals(0, rd.fields().size());
    }

    @Test
    void parameterDescriptionDecodesOids() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(3);
        buf.writeInt(Oids.INT4);
        buf.writeInt(Oids.TEXT);
        buf.writeInt(0); // unspecified
        ParameterDescription pd = ParameterDescription.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(3, pd.parameterCount());
        assertArrayEquals(new int[] {Oids.INT4, Oids.TEXT, 0}, pd.parameterTypeOids());
    }

    @Test
    void parameterDescriptionDecodesEmpty() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(0);
        ParameterDescription pd = ParameterDescription.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(0, pd.parameterCount());
    }

    @Test
    void noDataIsSingletonValue() {
        assertEquals(new NoData(), NoData.decode());
    }
}
