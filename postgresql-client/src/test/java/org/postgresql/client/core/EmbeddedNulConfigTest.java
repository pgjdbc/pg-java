package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Startup values go out NUL-terminated, so an embedded NUL is refused when the configuration is
 * built: as a PgConfigurationException, not an IllegalArgumentException from the wire encoder.
 */
class EmbeddedNulConfigTest {

    private static PgConfigurationException refuse(UnaryOperator<PgConnectionConfig.Builder> setting) {
        PgConnectionConfig.Builder builder =
                PgConnectionConfig.builder().host("h").user("app").database("db");
        return assertThrows(
                PgConfigurationException.class, () -> setting.apply(builder).build());
    }

    @Test
    void everyStartupValueIsChecked() {
        assertTrue(refuse(b -> b.user("ap\0p")).getMessage().contains("user"));
        assertTrue(refuse(b -> b.database("d\0b")).getMessage().contains("database"));
        assertTrue(refuse(b -> b.applicationName("a\0")).getMessage().contains("application_name"));
        assertTrue(refuse(b -> b.options("-c a=\0")).getMessage().contains("options"));
        assertTrue(refuse(b -> b.runtimeParameter("search_path", "a\0b"))
                .getMessage()
                .contains("search_path"));
        assertTrue(
                refuse(b -> b.runtimeParameter("bad\0name", "x")).getMessage().contains("name"));
    }

    @Test
    void passwordIsCheckedWithoutBeingQuoted() {
        PgConfigurationException e = refuse(b -> b.password("s3c\0ret"));
        assertTrue(e.getMessage().contains("password"), e.getMessage());
        assertFalse(e.getMessage().contains("s3c"), e.getMessage());
    }
}
