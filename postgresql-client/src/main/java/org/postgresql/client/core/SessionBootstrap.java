package org.postgresql.client.core;

import java.nio.charset.Charset;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private static final Logger LOG = LoggerFactory.getLogger(SessionBootstrap.class);

    private SessionBootstrap() {}

    static SessionState bootstrap(CoreConnection connection, PgConnectionConfig config) {
        Map<String, String> parameters = connection.parameters();
        // A SQL_ASCII server neither validates nor converts text: it hands the client whatever
        // bytes were stored, regardless of the session client_encoding. Any stored non-ASCII data
        // will fail the strict decode (N1.19) at read time; warn up front so the failure is
        // attributable to the database encoding rather than to the driver.
        String serverEncoding = parameters.get("server_encoding");
        if ("SQL_ASCII".equalsIgnoreCase(serverEncoding)) {
            LOG.warn("server_encoding is SQL_ASCII: the server stores and returns text bytes without"
                    + " validation or conversion, so non-ASCII data will fail to decode. Consider"
                    + " migrating the database to a real encoding (for example UTF8).");
        }
        if (config.forceSessionDefaults()) {
            ensure(connection, parameters, "client_encoding", "UTF8", value -> value.equalsIgnoreCase("UTF8"));
            ensure(connection, parameters, "DateStyle", "ISO", value -> value.toUpperCase(Locale.ROOT)
                    .startsWith("ISO"));
            ensure(connection, parameters, "IntervalStyle", "iso_8601", value -> value.equalsIgnoreCase("iso_8601"));
            // The JDBC placeholder-rewrite lexer assumes standard string literals; under
            // standard_conforming_strings=off a backslash-escaped quote (e.g. 'It\'s') is a full
            // backslash-escape string server-side, which the lexer would mis-close and desync every
            // following '?' placeholder. Refuse it up front rather than corrupt queries silently.
            // Callers who must keep it off can set forceSessionDefaults(false) and take responsibility
            // for the relaxed lexing guarantee (ADR-0011).
            if ("off".equalsIgnoreCase(parameters.getOrDefault("standard_conforming_strings", "on"))) {
                throw new PgConnectionException(
                        "standard_conforming_strings is off; this driver requires it on (the SQL lexer assumes"
                                + " standard string literals). Enable it on the server or role, or set"
                                + " forceSessionDefaults(false) to relax this.");
            }
            // Pre-12 servers print float4/float8 text output rounded to the type's decimal
            // precision by default, which silently loses bits on decode. Raising
            // extra_float_digits makes the output round-trip exact. PG 12+ already prints
            // shortest-exact representations, and pre-9.0 servers cap the setting at 2.
            ServerVersion version = connection.capabilities().serverVersion();
            if (!version.atLeastMajor(12)) {
                setParameter(connection, "extra_float_digits", version.atLeastMajor(9) ? "3" : "2");
            }
        }

        String encoding = currentValue(connection, parameters, "client_encoding");
        Charset charset = PgEncodings.toCharset(encoding);
        String encodingWarning = nonAsciiEncodingWarning(encoding, charset);
        if (encodingWarning != null) {
            LOG.warn(encodingWarning);
        }
        boolean integerDatetimes = !"off".equalsIgnoreCase(parameters.getOrDefault("integer_datetimes", "on"));
        String timeZone = parameters.get("TimeZone");
        String dateStyle = parameters.get("DateStyle");
        boolean standardConformingStrings =
                !"off".equalsIgnoreCase(parameters.getOrDefault("standard_conforming_strings", "on"));
        return new SessionState(
                connection.capabilities(), charset, integerDatetimes, timeZone, dateStyle, standardConformingStrings);
    }

    /**
     * The warning for a session encoding the protocol layer does not speak. Values are decoded
     * and encoded with the session {@link Charset}, but the wire strings around them -- SQL text,
     * identifiers, statement and portal names, and inbound column names and error fields -- are
     * UTF-8 by construction in {@code postgresql-client-protocol}. That is invisible under any
     * ASCII-compatible encoding, and under UTF-8 it is exactly right; only an encoding that does
     * not agree with ASCII on the low 128 code points can silently mangle them. Reachable only via
     * {@code forceSessionDefaults(false)}, which is what turns the UTF-8 request off (ADR-0011).
     * Returns the warning, or {@code null} when the encoding is compatible; package-private for
     * direct unit testing.
     */
    static @Nullable String nonAsciiEncodingWarning(@Nullable String encoding, Charset charset) {
        if (isAsciiCompatible(charset)) {
            return null;
        }
        return "client_encoding is " + encoding + ", which does not agree with ASCII: this driver encodes SQL"
                + " text, identifiers and statement names, and decodes column names and error message fields,"
                + " as UTF-8 regardless of the session encoding (ADR-0011). Values themselves use "
                + charset.name() + " and are unaffected. Use an ASCII-compatible client_encoding (UTF8 is the"
                + " driver default) if any of those carry non-ASCII text.";
    }

    /** Whether {@code charset} encodes every ASCII character as itself, one byte per character. */
    private static boolean isAsciiCompatible(Charset charset) {
        // Encode the printable ASCII range and check it comes back byte-for-byte. Cheap (once per
        // connection, and only for a session that opted out of the forced UTF-8) and exact, where a
        // name-based allowlist would have to track every charset the JDK might return.
        byte[] probe = ASCII_PROBE.getBytes(charset);
        return java.util.Arrays.equals(probe, ASCII_PROBE.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    /** The printable ASCII range, used to test an encoding for ASCII compatibility. */
    private static final String ASCII_PROBE = asciiProbe();

    private static String asciiProbe() {
        StringBuilder ascii = new StringBuilder(0x60);
        for (char c = 0x20; c < 0x7F; c++) {
            ascii.append(c);
        }
        return ascii.toString();
    }

    /** Verifies a forced session default, re-asserting it with SET (and re-checking) if needed. */
    private static void ensure(
            CoreConnection connection,
            Map<String, String> parameters,
            String name,
            String required,
            java.util.function.Predicate<String> matches) {
        String reported = parameters.get(name);
        if (reported != null && matches.test(reported)) {
            return;
        }
        setParameter(connection, name, required);
        String confirmed = runShow(connection, name);
        if (confirmed == null || !matches.test(confirmed)) {
            throw new PgConnectionException("server would not honor the required session setting " + name + "="
                    + required + " (reported '" + confirmed + "'); set forceSessionDefaults(false) to relax this");
        }
    }

    /** The current value of a setting, from ParameterStatus when present, otherwise via SHOW. */
    private static @Nullable String currentValue(
            CoreConnection connection, Map<String, String> parameters, String name) {
        String reported = parameters.get(name);
        return reported != null ? reported : runShow(connection, name);
    }

    // The resource is opened to be closed -- running the SET is the point, the rows are not.
    @SuppressWarnings("try")
    private static void setParameter(CoreConnection connection, String name, String value) {
        // SET returns no rows; the try-with-resources drains to ReadyForQuery.
        try (PgResultStream ignored = connection.execute("SET " + name + " TO '" + value + "'")) {
            // nothing to read
        }
    }

    private static @Nullable String runShow(CoreConnection connection, String name) {
        try (PgResultStream rs = connection.execute("SHOW " + name)) {
            if (rs.next()) {
                return rs.currentRow().getString(1);
            }
            return null;
        }
    }
}
