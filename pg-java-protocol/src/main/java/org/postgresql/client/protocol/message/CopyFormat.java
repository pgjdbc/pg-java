package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * The body shared by {@code CopyInResponse}, {@code CopyOutResponse}, and
 * {@code CopyBothResponse}: an overall COPY format (0 text, 1 binary) followed by an
 * int16 column count and a per-column int16 format code.
 */
record CopyFormat(int overallFormat, int[] columnFormatCodes) {

    static CopyFormat decode(PgReadBuffer payload) {
        int overallFormat = payload.readUnsignedByte();
        int columnCount = payload.readUnsignedShort();
        int[] columnFormatCodes = new int[columnCount];
        for (int i = 0; i < columnCount; i++) {
            columnFormatCodes[i] = payload.readUnsignedShort();
        }
        return new CopyFormat(overallFormat, columnFormatCodes);
    }
}
