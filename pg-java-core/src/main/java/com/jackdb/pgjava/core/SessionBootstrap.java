package com.jackdb.pgjava.core;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves and enforces session defaults immediately after authentication (ADR-0011).
 *
 * <p>The startup message already requests {@code client_encoding=UTF8}, {@code DateStyle=ISO},
 * and {@code IntervalStyle=iso_8601} when {@code forceSessionDefaults} is set. This step
 * confirms the server honored them from the reported {@code ParameterStatus}; if a value
 * differs it re-asserts with a {@code SET} and verifies via {@code SHOW}, failing closed if the
 * server still will not honor it rather than decoding against a wrong assumption. It then maps
 * {@code client_encoding} to a Java {@link Charset} and records {@code integer_datetimes} and
 * {@code TimeZone}.
 */
final class SessionBootstrap {

    private SessionBootstrap() {}

    static SessionState bootstrap(CoreConnection connection, PgConnectionConfig config) {
        Map<String, String> parameters = connection.parameters();
        if (config.forceSessionDefaults()) {
            ensure(connection, parameters, "client_encoding", "UTF8", value -> value.equalsIgnoreCase("UTF8"));
            ensure(connection, parameters, "DateStyle", "ISO", value -> value.toUpperCase(Locale.ROOT).startsWith("ISO"));
            ensure(connection, parameters, "IntervalStyle", "iso_8601", value -> value.equalsIgnoreCase("iso_8601"));
        }

        String encoding = currentValue(connection, parameters, "client_encoding");
        Charset charset = resolveCharset(encoding);
        boolean integerDatetimes = !"off".equalsIgnoreCase(parameters.getOrDefault("integer_datetimes", "on"));
        String timeZone = parameters.get("TimeZone");
        return new SessionState(connection.capabilities(), charset, integerDatetimes, timeZone);
    }

    /** Verifies a forced session default, re-asserting it with SET (and re-checking) if needed. */
    private static void ensure(
            CoreConnection connection, Map<String, String> parameters, String name, String required,
            java.util.function.Predicate<String> matches) {
        String reported = parameters.get(name);
        if (reported != null && matches.test(reported)) {
            return;
        }
        setParameter(connection, name, required);
        String confirmed = runShow(connection, name);
        if (confirmed == null || !matches.test(confirmed)) {
            throw new PgConnectionException(
                    "server would not honor the required session setting " + name + "=" + required
                            + " (reported '" + confirmed + "'); set forceSessionDefaults(false) to relax this");
        }
    }

    /** The current value of a setting, from ParameterStatus when present, otherwise via SHOW. */
    private static String currentValue(CoreConnection connection, Map<String, String> parameters, String name) {
        String reported = parameters.get(name);
        return reported != null ? reported : runShow(connection, name);
    }

    private static void setParameter(CoreConnection connection, String name, String value) {
        // SET returns no rows; the try-with-resources drains to ReadyForQuery.
        try (PgResultStream ignored = connection.execute("SET " + name + " TO '" + value + "'")) {
            // nothing to read
        }
    }

    private static String runShow(CoreConnection connection, String name) {
        try (PgResultStream rs = connection.execute("SHOW " + name)) {
            if (rs.next()) {
                return rs.currentRow().getString(1);
            }
            return null;
        }
    }

    /** Maps a PostgreSQL client encoding name to a Java charset (UTF-8 when unknown). */
    private static Charset resolveCharset(String encoding) {
        if (encoding == null) {
            return StandardCharsets.UTF_8;
        }
        return switch (encoding.toUpperCase(Locale.ROOT)) {
            case "UTF8", "UTF-8", "UNICODE" -> StandardCharsets.UTF_8;
            case "SQL_ASCII" -> StandardCharsets.US_ASCII;
            case "LATIN1", "ISO88591" -> StandardCharsets.ISO_8859_1;
            case "LATIN9", "ISO885915" -> tryCharset("ISO-8859-15");
            case "WIN1252" -> tryCharset("windows-1252");
            default -> tryCharset(encoding);
        };
    }

    private static Charset tryCharset(String name) {
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }
}
