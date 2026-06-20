package com.jackdb.pgjava.core;

import java.nio.charset.Charset;

/**
 * The session-level state resolved right after authentication (ADR-0011): the connection's
 * capabilities, the client encoding mapped to a Java {@link Charset}, whether the server uses
 * 64-bit integer datetimes, and the session time zone.
 *
 * @param capabilities version-dependent feature set for this connection
 * @param clientEncoding the negotiated client encoding as a Java charset (UTF-8 by default)
 * @param integerDatetimes whether timestamps are 64-bit integers (true on all supported servers)
 * @param timeZone the session {@code TimeZone}, or {@code null} if the server did not report it
 */
public record SessionState(
        Capabilities capabilities, Charset clientEncoding, boolean integerDatetimes, String timeZone) {}
