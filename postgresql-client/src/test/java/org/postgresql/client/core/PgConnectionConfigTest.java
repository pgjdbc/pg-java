package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.Redaction;

class PgConnectionConfigTest {

    @Test
    void buildsWithDefaults() {
        PgConnectionConfig config =
                PgConnectionConfig.builder().host("db.example.com").user("app").build();

        assertEquals(1, config.hosts().size());
        assertEquals("db.example.com", config.firstHost().host());
        assertEquals(HostAndPort.DEFAULT_PORT, config.firstHost().port());
        assertEquals("app", config.user());
        // database defaults to the user when unset (libpq behavior).
        assertEquals("app", config.database());
        assertEquals(ProtocolVersionPolicy.V3_0, config.protocolVersionPolicy());
        assertEquals(SslMode.PREFER, config.sslMode());
        assertTrue(config.forceSessionDefaults());
        assertFalse(config.isMultiHost());
    }

    @Test
    void requiresHostAndUser() {
        assertThrows(
                PgConfigurationException.class,
                () -> PgConnectionConfig.builder().user("app").build());
        assertThrows(
                PgConfigurationException.class,
                () -> PgConnectionConfig.builder().host("h").build());
    }

    @Test
    void recordsMultipleHosts() {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("a", 5432)
                .host("b", 5433)
                .user("app")
                .build();
        assertTrue(config.isMultiHost());
        assertEquals(5433, config.hosts().get(1).port());
    }

    @Test
    void carriesTimeoutsParamsAndLimits() {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("u")
                .database("d")
                .applicationName("myapp")
                .connectTimeout(Duration.ofSeconds(10))
                .queryTimeout(Duration.ofSeconds(30))
                .runtimeParameter("search_path", "public")
                .options("-c statement_timeout=1000")
                .sizeLimits(new SizeLimits(1_000_000, 100_000))
                .protocolVersionPolicy(ProtocolVersionPolicy.LATEST)
                .build();

        assertEquals("d", config.database());
        assertEquals("myapp", config.applicationName());
        assertEquals(Duration.ofSeconds(10), config.connectTimeout());
        assertEquals(Duration.ofSeconds(30), config.queryTimeout());
        assertEquals("public", config.runtimeParameters().get("search_path"));
        assertEquals("-c statement_timeout=1000", config.options());
        assertEquals(1_000_000, config.sizeLimits().maxMessageLength());
        assertEquals(ProtocolVersionPolicy.LATEST, config.protocolVersionPolicy());
    }

    @Test
    void toStringRedactsPassword() {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("u")
                .password("s3cret")
                .build();
        String text = config.toString();
        assertFalse(text.contains("s3cret"));
        assertTrue(text.contains(Redaction.REDACTED));
    }

    @Test
    void passwordIsClearable() {
        Secret secret = Secret.copyOf("pw");
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("u")
                .password(secret)
                .build();
        config.password().clear();
        assertTrue(config.password().isCleared());
    }

    @Test
    void runtimeParametersAreImmutable() {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("u")
                .runtimeParameter("a", "b")
                .build();
        assertThrows(UnsupportedOperationException.class, () -> config.runtimeParameters()
                .clear());
    }
}
