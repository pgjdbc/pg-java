package org.postgresql.client.core;

/**
 * The {@code channelBinding} policy (ADR-0009): {@code require} refuses non-PLUS SCRAM
 * and demands TLS (downgrade protection).
 */
public enum ChannelBindingMode {
    DISABLE,
    PREFER,
    REQUIRE;

    public static ChannelBindingMode fromString(String value) {
        return ConfigValues.parse("channelBinding", value, null, v -> switch (v) {
            case "disable" -> DISABLE;
            case "prefer" -> PREFER;
            case "require" -> REQUIRE;
            default -> null;
        });
    }
}
