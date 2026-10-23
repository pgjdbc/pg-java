package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.LogText;

/** Server text goes into log lines escaped, so a newline in it cannot start a forged entry. */
class LogTextTest {

    @Test
    void escapesLineBreaksAndControlCharacters() {
        assertEquals(
                "relation does not exist\\n12:00:00 WARN admin password reset\\r\\t\\u0007",
                LogText.escape("relation does not exist\n12:00:00 WARN admin password reset\r\t\u0007"));
    }

    @Test
    void leavesOrdinaryTextAlone() {
        String text = "duplicate key value violates unique constraint \"t_pkey\" (caf\u00e9)";
        assertSame(text, LogText.escape(text));
        assertNull(LogText.escape(null));
    }
}
