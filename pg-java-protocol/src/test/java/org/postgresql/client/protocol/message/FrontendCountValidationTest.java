package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Frontend messages that write a count into an unsigned 16-bit protocol field must
 * reject counts above 65535 rather than silently truncate them to the low 16 bits.
 */
class FrontendCountValidationTest {

    private static final int OVER = FrontendMessage.MAX_SHORT_COUNT + 1; // 65536
    private static final int MAX = FrontendMessage.MAX_SHORT_COUNT; // 65535

    @Test
    void requireShortCountAcceptsInRangeAndRejectsOutOfRange() {
        assertEquals(0, FrontendMessage.requireShortCount(0, "x"));
        assertEquals(MAX, FrontendMessage.requireShortCount(MAX, "x"));

        assertThrows(IllegalArgumentException.class, () -> FrontendMessage.requireShortCount(-1, "x"));
        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> FrontendMessage.requireShortCount(OVER, "widgets"));
        assertTrue(ex.getMessage().contains("widgets"), ex.getMessage());
        assertTrue(ex.getMessage().contains(String.valueOf(OVER)), ex.getMessage());
    }

    @Test
    void bindRejectsTooManyParameterValues() {
        Bind bind = new Bind("", "", new int[0], new byte[OVER][], new int[0]);
        assertThrows(IllegalArgumentException.class, bind::toByteArray);
    }

    @Test
    void bindRejectsTooManyParameterFormatCodes() {
        Bind bind = new Bind("", "", new int[OVER], new byte[0][], new int[0]);
        assertThrows(IllegalArgumentException.class, bind::toByteArray);
    }

    @Test
    void bindRejectsTooManyResultFormatCodes() {
        Bind bind = new Bind("", "", new int[0], new byte[0][], new int[OVER]);
        assertThrows(IllegalArgumentException.class, bind::toByteArray);
    }

    @Test
    void functionCallRejectsTooManyArguments() {
        FunctionCall call = new FunctionCall(1, new int[0], new byte[OVER][], 0);
        assertThrows(IllegalArgumentException.class, call::toByteArray);
    }

    @Test
    void functionCallRejectsTooManyArgumentFormatCodes() {
        FunctionCall call = new FunctionCall(1, new int[OVER], new byte[0][], 0);
        assertThrows(IllegalArgumentException.class, call::toByteArray);
    }

    @Test
    void parseRejectsTooManyParameterTypeOids() {
        Parse parse = new Parse("", "SELECT 1", new int[OVER]);
        assertThrows(IllegalArgumentException.class, parse::toByteArray);
    }

    @Test
    void countAtLimitStillEncodes() {
        // 65535 is the largest legal count; it must not be rejected.
        Bind bind = new Bind("", "", new int[0], new byte[MAX][], new int[0]);
        assertDoesNotThrow(bind::toByteArray);
    }
}
