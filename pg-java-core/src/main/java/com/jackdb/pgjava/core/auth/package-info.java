/**
 * Authentication for the startup handshake (ADR-0009, ADR-0010): the {@link
 * com.jackdb.pgjava.core.auth.Authenticator} strategy drives the server's authentication request
 * flow (cleartext, MD5, SCRAM with channel binding), the {@link
 * com.jackdb.pgjava.core.auth.AuthenticationProvider} SPI supplies credentials at connect time,
 * and {@code Md5Authentication}/{@code ScramAuthentication} implement the individual mechanisms.
 * Exported, but Experimental per ADR-0020 until the SPI is deliberately committed.
 */
package com.jackdb.pgjava.core.auth;
