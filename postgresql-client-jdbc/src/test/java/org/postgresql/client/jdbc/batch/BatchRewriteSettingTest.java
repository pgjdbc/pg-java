package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.jdbc.batch.BatchRewriteSetting.Mode;

class BatchRewriteSettingTest {

    @Test
    void offLikeValuesAreDisabled() {
        for (String value : new String[] {"off", "false", "no", "0", "disable", "disabled", "OFF", "False", " no "}) {
            BatchRewriteSetting setting = BatchRewriteSetting.fromProperty(value);
            assertEquals(Mode.DISABLED, setting.mode(), value);
            assertFalse(setting.enabled(), value);
            assertNull(setting.selector(), value);
        }
    }

    @Test
    void nullAndBlankAreDisabled() {
        assertEquals(Mode.DISABLED, BatchRewriteSetting.fromProperty(null).mode());
        assertEquals(Mode.DISABLED, BatchRewriteSetting.fromProperty("").mode());
        assertEquals(Mode.DISABLED, BatchRewriteSetting.fromProperty("   ").mode());
    }

    @Test
    void onLikeValuesSelectLatest() {
        for (String value : new String[] {"on", "yes", "true", "1", "latest", "default", "ON", "Yes", " true "}) {
            BatchRewriteSetting setting = BatchRewriteSetting.fromProperty(value);
            assertEquals(Mode.LATEST, setting.mode(), value);
            assertTrue(setting.enabled(), value);
            assertNull(setting.selector(), value);
        }
    }

    @Test
    void anyOtherTokenIsAPinnedSelector() {
        BatchRewriteSetting version = BatchRewriteSetting.fromProperty("builtin/insert@1");
        assertEquals(Mode.PINNED, version.mode());
        assertTrue(version.enabled());
        assertEquals("builtin/insert@1", version.selector());

        BatchRewriteSetting className = BatchRewriteSetting.fromProperty("com.example.MyRewriter");
        assertEquals(Mode.PINNED, className.mode());
        assertEquals("com.example.MyRewriter", className.selector());
    }

    @Test
    void pinnedSelectorIsWhitespaceTrimmedButCasePreserved() {
        BatchRewriteSetting setting = BatchRewriteSetting.fromProperty("  Builtin/Insert@2  ");
        assertEquals(Mode.PINNED, setting.mode());
        assertEquals("Builtin/Insert@2", setting.selector());
    }

    @Test
    void constructorRejectsSelectorModeMismatch() {
        assertThrows(IllegalArgumentException.class, () -> new BatchRewriteSetting(Mode.PINNED, null));
        assertThrows(IllegalArgumentException.class, () -> new BatchRewriteSetting(Mode.DISABLED, "x"));
        assertThrows(IllegalArgumentException.class, () -> new BatchRewriteSetting(Mode.LATEST, "x"));
        assertThrows(IllegalArgumentException.class, () -> new BatchRewriteSetting(null, null));
    }
}
