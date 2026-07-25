package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code ParameterDescription} ('t'): the data type OIDs of the parameters
 * of a prepared statement, in order. An int16 count followed by that many int32 OIDs.
 *
 * <p>An OID of 0 means the server did not infer a type for that parameter.
 */
public record ParameterDescription(int[] parameterTypeOids) implements BackendMessage {

    public static ParameterDescription decode(PgReadBuffer payload) {
        int count = payload.readUnsignedShort();
        int[] oids = new int[count];
        for (int i = 0; i < count; i++) {
            oids[i] = payload.readInt();
        }
        return new ParameterDescription(oids);
    }

    /** Number of parameters described. */
    public int parameterCount() {
        return parameterTypeOids.length;
    }
}
