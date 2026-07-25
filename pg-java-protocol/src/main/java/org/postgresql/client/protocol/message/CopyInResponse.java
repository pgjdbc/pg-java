package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code CopyInResponse} ('G'): the server is ready to receive {@code COPY ... FROM STDIN}
 * data. Reports the overall format (0 text, 1 binary) and a format code per column.
 */
public record CopyInResponse(int overallFormat, int[] columnFormatCodes) implements BackendMessage {

    public static CopyInResponse decode(PgReadBuffer payload) {
        CopyFormat format = CopyFormat.decode(payload);
        return new CopyInResponse(format.overallFormat(), format.columnFormatCodes());
    }

    public int columnCount() {
        return columnFormatCodes.length;
    }
}
