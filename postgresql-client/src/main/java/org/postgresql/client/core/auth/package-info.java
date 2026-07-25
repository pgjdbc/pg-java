/**
 * Authentication for the startup handshake (ADR-0009, ADR-0010): the {@link
 * org.postgresql.client.core.auth.Authenticator} strategy drives the server's authentication request
 * flow (cleartext, MD5, SCRAM with channel binding), the {@link
 * org.postgresql.client.core.auth.AuthenticationProvider} SPI supplies credentials at connect time,
 * and {@code Md5Mechanism}/{@code ScramMechanism} implement the individual mechanisms.
 * Exported, but Experimental per ADR-0020 until the SPI is deliberately committed.
 */
package org.postgresql.client.core.auth;
