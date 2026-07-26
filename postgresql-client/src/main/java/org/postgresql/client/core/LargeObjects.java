package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.buffer.BinaryNumbers;

/**
 * Constants and helpers for the large-object fastpath API (Phase 19). The {@code lo_*} function
 * OIDs are stable built-ins, safe to hard-code; values are exchanged in binary over the legacy
 * function-call protocol. Large objects must be used inside a transaction.
 */
final class LargeObjects {

    private LargeObjects() {}

    // Stable lo_* function OIDs.
    static final int LO_CREAT = 957;
    static final int LO_CREATE = 715;
    static final int LO_OPEN = 952;
    static final int LO_CLOSE = 953;
    static final int LO_READ = 954;
    static final int LO_WRITE = 955;
    static final int LO_LSEEK = 956;
    static final int LO_TELL = 958;
    static final int LO_UNLINK = 964;

    // Truncation (lo_truncate is 8.3+; the 64-bit variant is 9.3+, ADR-0004).
    static final int LO_TRUNCATE = 1004;

    // 64-bit seek/tell/truncate variants (PostgreSQL 9.3+, so present on every supported server,
    // ADR-0004). Older servers in the best-effort matrix reach these through the 32-bit fallbacks
    // in PgLargeObject, gated on Capabilities.supportsLargeObject64().
    static final int LO_LSEEK64 = 3170;
    static final int LO_TELL64 = 3171;
    static final int LO_TRUNCATE64 = 3172;

    // Open modes (pg_largeobject inv_api).
    static final int INV_WRITE = 0x00020000;
    static final int INV_READ = 0x00040000;

    // lo_lseek whence values.
    static final int SEEK_SET = 0;
    static final int SEEK_CUR = 1;
    static final int SEEK_END = 2;

    /** Encodes an int as 4 big-endian bytes (the binary int4/oid wire form). */
    static byte[] int4(int value) {
        return new byte[] {(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    /**
     * The result of a {@code lo_*} fastpath call, which is never SQL NULL: every one of these
     * functions is declared to return a value. A null means the server answered a FunctionCallResponse
     * with a -1 length, so treat it as a protocol violation rather than decoding it as a zero.
     */
    static byte[] required(byte @Nullable [] result, String function) {
        if (result == null) {
            throw new PgConnectionException(function + " returned no result");
        }
        return result;
    }

    /** Decodes a 4-byte big-endian int result (int4/oid/fd). */
    static int toInt4(byte[] bytes) {
        if (bytes.length != 4) {
            throw new PgException("expected a 4-byte large-object result, got " + bytes.length + " bytes");
        }
        return BinaryNumbers.int32(bytes, 0);
    }

    /** Encodes a long as 8 big-endian bytes (the binary int8 wire form). */
    static byte[] int8(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) value;
            value >>>= 8;
        }
        return out;
    }

    /** Decodes an 8-byte big-endian long result (int8 position). */
    static long toInt8(byte[] bytes) {
        if (bytes.length != 8) {
            throw new PgException("expected an 8-byte large-object result, got " + bytes.length + " bytes");
        }
        return BinaryNumbers.int64(bytes, 0);
    }
}
