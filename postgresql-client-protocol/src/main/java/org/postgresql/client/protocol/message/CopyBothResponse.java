package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code CopyBothResponse} ('W'): the server is starting bidirectional COPY,
 * used by streaming replication. Same body as the in/out COPY responses.
 */
public record CopyBothResponse(int overallFormat, int[] columnFormatCodes) implements BackendMessage {

    public static CopyBothResponse decode(PgReadBuffer payload) {
        CopyFormat format = CopyFormat.decode(payload);
        return new CopyBothResponse(format.overallFormat(), format.columnFormatCodes());
    }

    public int columnCount() {
        return columnFormatCodes.length;
    }
}
