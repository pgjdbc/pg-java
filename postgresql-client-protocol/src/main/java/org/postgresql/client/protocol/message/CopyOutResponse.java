package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code CopyOutResponse} ('H'): the server is about to send {@code COPY ... TO STDOUT}
 * data. Reports the overall format (0 text, 1 binary) and a format code per column.
 */
public record CopyOutResponse(int overallFormat, int[] columnFormatCodes) implements BackendMessage {

    public static CopyOutResponse decode(PgReadBuffer payload) {
        CopyFormat format = CopyFormat.decode(payload);
        return new CopyOutResponse(format.overallFormat(), format.columnFormatCodes());
    }

    public int columnCount() {
        return columnFormatCodes.length;
    }
}
