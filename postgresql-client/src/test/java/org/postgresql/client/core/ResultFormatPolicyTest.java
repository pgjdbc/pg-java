package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.core.internal.ResultFormatPolicy;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;

/**
 * The conservative binary policy (N3.2): stable scalars and the fixed-width uuid/date/time/timestamp
 * types prefer binary; everything else stays text.
 */
class ResultFormatPolicyTest {

    private final CodecRegistry registry = Codecs.defaultRegistry();

    @Test
    void stableScalarsPreferBinary() {
        int[] binaryOids = {Oids.BOOL, Oids.INT2, Oids.INT4, Oids.INT8, Oids.OID, Oids.FLOAT4, Oids.FLOAT8, Oids.BYTEA};
        for (int oid : binaryOids) {
            assertEquals(
                    ProtocolConstants.FORMAT_BINARY,
                    registry.forOid(oid).preferredFormat(),
                    "expected binary preference for oid " + oid);
        }
    }

    @Test
    void fixedWidthUuidAndTemporalsPreferBinary() {
        // uuid/date/time/timestamp have a direct binary decoder; timestamptz decodes binary too,
        // rendered in the session zone to match the text offset (its binary form is offset-less UTC).
        int[] binaryOids = {Oids.UUID, Oids.DATE, Oids.TIME, Oids.TIMESTAMP, Oids.TIMESTAMPTZ};
        for (int oid : binaryOids) {
            assertEquals(
                    ProtocolConstants.FORMAT_BINARY,
                    registry.forOid(oid).preferredFormat(),
                    "expected binary preference for oid " + oid);
        }
    }

    @Test
    void offsetAndCompositeTemporalsStayText() {
        // timetz/interval keep text (offset/composite forms with no binary decoder yet).
        int[] textOids = {Oids.TIMETZ, Oids.INTERVAL};
        for (int oid : textOids) {
            assertEquals(
                    ProtocolConstants.FORMAT_TEXT,
                    registry.forOid(oid).preferredFormat(),
                    "expected text preference for oid " + oid);
        }
    }

    @Test
    void oidHasItsOwnFourByteCodec() {
        // analysis-004 F9: the binary preference for oid used to be enshrined via Int8Codec,
        // whose 8-byte decoder threw on the server's 4-byte binary oid.
        assertNotSame(
                registry.forOid(Oids.INT8),
                registry.forOid(Oids.OID),
                "oid must not share int8's 8-byte binary decoder");
    }

    @Test
    void numericPrefersBinaryTextStaysText() {
        // numeric now has a binary decoder (N5.5); text's binary form is identical bytes, so it stays text.
        assertEquals(
                ProtocolConstants.FORMAT_BINARY, registry.forOid(Oids.NUMERIC).preferredFormat());
        assertEquals(ProtocolConstants.FORMAT_TEXT, registry.forOid(Oids.TEXT).preferredFormat());
    }

    @Test
    void forColumnsRequestsPerColumnBinaryWhenAnyColumnIsBinary() {
        assertArrayEquals(
                new int[] {ProtocolConstants.FORMAT_BINARY, ProtocolConstants.FORMAT_TEXT},
                ResultFormatPolicy.TEXT.forColumns(new int[] {Oids.INT4, Oids.TEXT}, registry));
    }

    @Test
    void forColumnsStaysCompactAllTextWhenNoColumnIsBinary() {
        assertEquals(0, ResultFormatPolicy.TEXT.forColumns(new int[] {Oids.TEXT, Oids.INTERVAL}, registry).length);
    }

    @Test
    void forColumnsTreatsUnknownOidAsText() {
        assertEquals(0, ResultFormatPolicy.TEXT.forColumns(new int[] {999_999}, registry).length);
    }
}
