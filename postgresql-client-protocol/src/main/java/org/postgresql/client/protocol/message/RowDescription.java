package org.postgresql.client.protocol.message;

import java.util.List;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code RowDescription} ('T'): describes the columns of a result set. An
 * int16 field count followed by that many per-column descriptors.
 */
public record RowDescription(List<FieldDescription> fields) implements BackendMessage {

    public static RowDescription decode(PgReadBuffer payload) {
        int count = payload.readUnsignedShort();
        FieldDescription[] fields = new FieldDescription[count];
        for (int i = 0; i < count; i++) {
            String name = payload.readCString();
            int tableOid = payload.readInt();
            int columnAttributeNumber = payload.readShort();
            int typeOid = payload.readInt();
            int typeSize = payload.readShort();
            int typeModifier = payload.readInt();
            int formatCode = payload.readUnsignedShort();
            fields[i] = new FieldDescription(
                    name, tableOid, columnAttributeNumber, typeOid, typeSize, typeModifier, formatCode);
        }
        return new RowDescription(List.of(fields));
    }

    /** Number of columns described. */
    public int fieldCount() {
        return fields.size();
    }
}
