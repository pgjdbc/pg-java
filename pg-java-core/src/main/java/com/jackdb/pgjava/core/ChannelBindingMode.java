package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * The {@code channelBinding} policy (ADR-0009): {@code require} refuses non-PLUS SCRAM
 * and demands TLS (downgrade protection).
 */
public enum ChannelBindingMode {
    DISABLE,
    PREFER,
    REQUIRE;

    public static ChannelBindingMode fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("channelBinding is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "disable" -> DISABLE;
            case "prefer" -> PREFER;
            case "require" -> REQUIRE;
            default -> throw new PgConfigurationException("invalid channelBinding: " + value);
        };
    }
}
