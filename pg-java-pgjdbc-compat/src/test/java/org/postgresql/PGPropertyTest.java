package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Properties;
import org.junit.jupiter.api.Test;

class PGPropertyTest {

    @Test
    void everyPropertyHasAClassificationEntry() {
        for (PGProperty property : PGProperty.values()) {
            assertNotNull(
                    PgPropertyMappings.get(property.getName()),
                    "PGProperty." + property.name() + " (" + property.getName()
                            + ") has no PgPropertyMappings entry");
        }
    }

    @Test
    void forNameResolvesByPropertyName() {
        assertEquals(PGProperty.PREPARE_THRESHOLD, PGProperty.forName("prepareThreshold"));
        assertEquals(PGProperty.APPLICATION_NAME, PGProperty.forName("ApplicationName"));
        assertNull(PGProperty.forName("nope"));
    }

    @Test
    void getReturnsValueOrDefault() {
        Properties props = new Properties();
        assertEquals("5", PGProperty.PREPARE_THRESHOLD.get(props)); // default
        PGProperty.PREPARE_THRESHOLD.set(props, 9);
        assertEquals("9", PGProperty.PREPARE_THRESHOLD.get(props));
        assertEquals(9, PGProperty.PREPARE_THRESHOLD.getInt(props));
    }

    @Test
    void setStringSetClearAndPresence() {
        Properties props = new Properties();
        assertFalse(PGProperty.USER.isPresent(props));
        assertNull(PGProperty.USER.getSetString(props));
        PGProperty.USER.set(props, "bob");
        assertTrue(PGProperty.USER.isPresent(props));
        assertEquals("bob", PGProperty.USER.getSetString(props));
        PGProperty.USER.set(props, (String) null);
        assertFalse(PGProperty.USER.isPresent(props));
    }

    @Test
    void booleanAccessor() {
        Properties props = new Properties();
        PGProperty.READ_ONLY.set(props, true);
        assertTrue(PGProperty.READ_ONLY.getBoolean(props));
    }

    @Test
    void toDriverPropertyInfoCarriesChoices() {
        var info = PGProperty.PREFER_QUERY_MODE.toDriverPropertyInfo(new Properties());
        assertEquals("preferQueryMode", info.name);
        assertNotNull(info.choices);
        assertTrue(info.choices.length > 0);
    }
}
