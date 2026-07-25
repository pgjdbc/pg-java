package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ServerVersionTest {

    @Test
    void constantsEncodeTheXxyyzzNumber() {
        assertEquals(90100, ServerVersion.v9_1.getVersionNum());
        assertEquals(90500, ServerVersion.v9_5.getVersionNum());
        assertEquals(100000, ServerVersion.v10.getVersionNum());
        assertEquals(160000, ServerVersion.v16.getVersionNum());
        assertEquals(0, ServerVersion.INVALID.getVersionNum());
    }

    @Test
    void majorVersionNumber() {
        assertEquals(9, ServerVersion.v9_5.getMajorVersionNumber());
        assertEquals(16, ServerVersion.v16.getMajorVersionNumber());
    }

    @Test
    void fromParsesPreTenDottedVersions() {
        assertEquals(90401, ServerVersion.from("9.4.1").getVersionNum());
        assertEquals(90500, ServerVersion.from("9.5").getVersionNum());
    }

    @Test
    void fromParsesTenPlusVersions() {
        assertEquals(100005, ServerVersion.from("10.5").getVersionNum());
        assertEquals(160000, ServerVersion.from("16").getVersionNum());
        // Decorated product-version strings keep their leading numeric parts.
        assertEquals(160002, ServerVersion.from("16.2 (Debian 16.2-1)").getVersionNum());
    }

    @Test
    void fromAcceptsPreParsedNumberAndComparesByNumber() {
        assertEquals(90401, ServerVersion.from("90401").getVersionNum());
        assertEquals(
                ServerVersion.v9_5.getVersionNum(), ServerVersion.from("9.5.0").getVersionNum());
        assertTrue(ServerVersion.from("16").getVersionNum() >= ServerVersion.v10.getVersionNum());
    }

    @Test
    void fromReturnsZeroForUnparseable() {
        assertEquals(0, ServerVersion.from(null).getVersionNum());
        assertEquals(0, ServerVersion.from("").getVersionNum());
    }

    @Test
    void fromEqualityIsByVersionNumber() {
        assertEquals(ServerVersion.from("16"), ServerVersion.from("16.0.0"));
    }

    @Test
    void preParsedNumberWithTrailingPartsIsRejected() {
        assertThrows(
                NumberFormatException.class, () -> ServerVersion.from("90401.5").getVersionNum());
    }
}
