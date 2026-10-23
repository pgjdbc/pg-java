package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link HStoreConverter} text round-trips, mirroring pgjdbc's semantics. */
class HStoreConverterTest {

    @Test
    void rendersASinglePair() {
        assertEquals("\"a\"=>\"1\"", HStoreConverter.toString(Collections.singletonMap("a", 1)));
    }

    @Test
    void rendersNullValueAsUnquotedNull() {
        assertEquals("\"a\"=>NULL", HStoreConverter.toString(Collections.singletonMap("a", null)));
    }

    @Test
    void escapesQuotesAndBackslashes() {
        assertEquals("\"a\"=>\"t'e\ns\\\"t\"", HStoreConverter.toString(Collections.singletonMap("a", "t'e\ns\"t")));
        assertEquals(
                "\"ba\\\\ck\"=>\"\\\"q\\\"\"", HStoreConverter.toString(Collections.singletonMap("ba\\ck", "\"q\"")));
    }

    @Test
    void rendersEmptyMapAsEmptyString() {
        assertEquals("", HStoreConverter.toString(Map.of()));
    }

    @Test
    void joinsPairsWithComma() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("a", "1");
        map.put("b", "2");
        assertEquals("\"a\"=>\"1\",\"b\"=>\"2\"", HStoreConverter.toString(map));
    }

    @Test
    void parsesServerOutputWithSeparatorSpace() {
        Map<String, Object> expected = new HashMap<>();
        expected.put("a", "1");
        expected.put("b", "2");
        assertEquals(expected, HStoreConverter.fromString("\"a\"=>\"1\", \"b\"=>\"2\""));
    }

    @Test
    void parsesNullValue() {
        assertEquals(Collections.singletonMap("a", null), HStoreConverter.fromString("\"a\"=>NULL"));
    }

    @Test
    void parsesEscapedQuotesAndBackslashes() {
        assertEquals(Collections.singletonMap("a", "t'e\ns\"t"), HStoreConverter.fromString("\"a\"=>\"t'e\ns\\\"t\""));
        assertEquals(
                Collections.singletonMap("ba\\ck", "\"q\""), HStoreConverter.fromString("\"ba\\\\ck\"=>\"\\\"q\\\"\""));
    }

    @Test
    void parsesEmptyStringToEmptyMap() {
        assertEquals(Map.of(), HStoreConverter.fromString(""));
    }

    @Test
    void roundTripsThroughBothDirections() {
        Map<String, Object> map = new HashMap<>();
        map.put("k1", "plain");
        map.put("k\"2", "with \\ and \"");
        map.put("k3", null);
        assertEquals(map, HStoreConverter.fromString(HStoreConverter.toString(map)));
    }

    @Test
    void truncatedTextIsAnIllegalArgument() {
        for (String text : new String[] {"\"a\"=>", "\"a", "\"a\"=>\"b", "\"a\"=>\"b\\"}) {
            IllegalArgumentException e =
                    assertThrows(IllegalArgumentException.class, () -> HStoreConverter.fromString(text), text);
            assertTrue(e.getMessage().contains("hstore"), e.getMessage());
        }
    }
}
