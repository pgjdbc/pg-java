package org.postgresql.client.core;

import java.nio.charset.Charset;
import org.jspecify.annotations.Nullable;

/**
 * The session-level state resolved after authentication and kept current as runtime
 * {@code ParameterStatus} reports arrive (ADR-0011): the connection's capabilities, the client
 * encoding mapped to a Java {@link Charset}, whether the server uses 64-bit integer datetimes,
 * the session time zone, the date style, and whether standard-conforming strings are on.
 *
 * @param capabilities version-dependent feature set for this connection
 * @param clientEncoding the negotiated client encoding as a Java charset (UTF-8 by default)
 * @param integerDatetimes whether timestamps are 64-bit integers (true on all supported servers)
 * @param timeZone the session {@code TimeZone}, or {@code null} if the server did not report it
 * @param dateStyle the session {@code DateStyle} (forced to ISO by default), or {@code null}
 * @param standardConformingStrings whether {@code standard_conforming_strings} is on
 */
public record SessionState(
        Capabilities capabilities,
        Charset clientEncoding,
        boolean integerDatetimes,
        @Nullable String timeZone,
        @Nullable String dateStyle,
        boolean standardConformingStrings) {}
