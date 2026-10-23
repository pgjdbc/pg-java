package org.postgresql.client.core.auth;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.Secret;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.PasswordMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The credential-handling authenticator used for non-trust connections. A fresh instance is
 * created per connection because the SCRAM exchange is stateful across calls.
 *
 * <p>Dispatches on the server's {@code Authentication} request: cleartext password, MD5, and SCRAM
 * (incl. channel binding). The secret is normally the configured password, but when an
 * {@link AuthenticationProvider} is supplied it is resolved per connection instead (for example an
 * AWS RDS IAM token); the provider also sees the chosen mechanism and may reject it. The resolved
 * secret is a driver-owned {@link Secret}: the cleartext and MD5 paths zero it inline, and the
 * SCRAM secret (which lives across the multi-round-trip exchange) is zeroed by {@link #cleanup()},
 * which the orchestration calls on every handshake exit, success or failure (ADR-0010). The
 * caller-owned {@link Secret} in the configuration is left intact.
 */
@Experimental
public final class StandardAuthenticator implements Authenticator {

    private static final Logger LOG = LoggerFactory.getLogger(StandardAuthenticator.class);

    private final @Nullable AuthenticationProvider provider;
    private @Nullable ScramMechanism scram;

    /** Uses the configured password as the credential. */
    public StandardAuthenticator() {
        this(null);
    }

    /**
     * Resolves the credential through {@code provider} per connection, falling back to the
     * configured password when {@code provider} is {@code null}.
     */
    public StandardAuthenticator(@Nullable AuthenticationProvider provider) {
        this.provider = provider;
    }

    @Override
    public void handle(AuthenticationRequest request, AuthExchange exchange) {
        switch (request) {
            case AuthenticationRequest.CleartextPassword ignored -> cleartextPassword(exchange);
            case AuthenticationRequest.Md5Password md5 -> md5Password(md5, exchange);
            case AuthenticationRequest.Sasl sasl -> {
                if (scram != null) {
                    // Replacing the exchange would also orphan its secret, which cleanup() never zeroes.
                    throw new PgAuthenticationException("server restarted the SASL exchange");
                }
                scram = ScramMechanism.begin(sasl, exchange, requireSecret(AuthMethod.SCRAM, exchange));
            }
            case AuthenticationRequest.SaslContinue cont -> requireScram().continueExchange(cont, exchange);
            case AuthenticationRequest.SaslFinal fin -> requireScram().finish(fin);
            case AuthenticationRequest.Gss ignored -> throw unsupportedMechanism("GSSAPI");
            case AuthenticationRequest.GssContinue ignored -> throw unsupportedMechanism("GSSAPI");
            case AuthenticationRequest.Sspi ignored -> throw unsupportedMechanism("SSPI");
            case AuthenticationRequest.KerberosV5 ignored -> throw unsupportedMechanism("Kerberos V5");
            case AuthenticationRequest.Unknown unknown ->
                throw new PgAuthenticationException(
                        "unsupported authentication mechanism: unknown request subtype " + unknown.subtype());
            case AuthenticationRequest.Ok ignored ->
                throw new PgAuthenticationException("unexpected AuthenticationOk delivered to the authenticator");
        }
    }

    /**
     * A clear error for an authentication mechanism this driver does not perform. GSSAPI/Kerberos,
     * SSPI, and OAUTHBEARER are out of scope (ADR-0004); they are decoded only so this fails
     * cleanly rather than as a protocol violation.
     */
    private static PgAuthenticationException unsupportedMechanism(String name) {
        return new PgAuthenticationException("unsupported authentication mechanism: " + name);
    }

    /** Refuses an {@code AuthenticationOk} that arrives while a SCRAM exchange is still open, as libpq does. */
    @Override
    public void authenticationOk() {
        if (scram != null && !scram.isComplete()) {
            throw new PgAuthenticationException("server sent AuthenticationOk before completing the SCRAM exchange,"
                    + " so it never proved knowledge of the password (possible man-in-the-middle)");
        }
    }

    /** Zeroes the driver-owned SCRAM secret if one is in flight; a no-op otherwise. */
    @Override
    public void cleanup() {
        if (scram != null) {
            scram.close();
        }
    }

    private ScramMechanism requireScram() {
        if (scram == null) {
            throw new PgAuthenticationException("received a SASL continuation before the SASL exchange began");
        }
        return scram;
    }

    /** Sends the password in clear (it should only be used over TLS; see the require_auth policy). */
    private void cleartextPassword(AuthExchange exchange) {
        guardPlaintextDisclosure(AuthMethod.CLEARTEXT, exchange);
        try (Secret password = requireSecret(AuthMethod.CLEARTEXT, exchange)) {
            byte[] bytes = password.toUtf8Bytes();
            try {
                exchange.send(new PasswordMessage(bytes));
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    /** Hashes the password with the username and server salt; MD5 is deprecated but supported. */
    private void md5Password(AuthenticationRequest.Md5Password request, AuthExchange exchange) {
        guardPlaintextDisclosure(AuthMethod.MD5, exchange);
        try (Secret password = requireSecret(AuthMethod.MD5, exchange)) {
            byte[] passwordBytes = password.toUtf8Bytes();
            byte[] userBytes = exchange.config().user().getBytes(StandardCharsets.UTF_8);
            byte[] encoded = Md5Mechanism.encode(passwordBytes, userBytes, request.salt());
            Arrays.fill(passwordBytes, (byte) 0);
            try {
                exchange.send(new PasswordMessage(encoded));
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    /**
     * Refuses to disclose a password-derived credential over an unencrypted channel (N2.9,
     * analysis-004 F5). This is the gate that replaced the earlier warn-not-refuse posture: it
     * addresses the disclosure rather than the transport, so it costs nothing to a session whose
     * server asks for SCRAM (no password crosses the wire) and everything to one that would have
     * handed a password or an offline-crackable digest to whatever is on the other end.
     *
     * <p>Fires before the credential is sent, so it covers the harvest-then-drop case where the
     * connection never completes, and regardless of {@code sslmode}, because the server -- or an
     * interceptor posing as one -- chooses the method. Local Unix sockets are exempt (matching
     * N2.3), and {@code allowUnencryptedPasswordAuth} restores the libpq and pgjdbc behavior of
     * sending it anyway, downgraded to the warning this used to emit unconditionally.
     */
    private static void guardPlaintextDisclosure(AuthMethod method, AuthExchange exchange) {
        String warning = passwordOverPlaintextWarning(method, exchange.isTls(), exchange.host(), exchange.port());
        if (warning == null) {
            return; // encrypted, or a local Unix socket: nothing is exposed
        }
        if (!exchange.config().allowUnencryptedPasswordAuth()) {
            throw new PgAuthenticationException(passwordOverPlaintextRefusal(method, exchange.host(), exchange.port()));
        }
        LOG.warn(warning);
    }

    /** The refusal message. Package-private for tests. */
    static String passwordOverPlaintextRefusal(AuthMethod method, @Nullable String host, int port) {
        String exposure =
                method == AuthMethod.CLEARTEXT ? "the password itself" : "an offline-crackable password digest";
        return "refusing " + method.token() + " authentication over an unencrypted connection to " + host + ":" + port
                + ": " + exposure + " would be visible to any network observer, and the server -- or whatever is"
                + " answering in its place -- is what chose this method. Use sslmode=verify-full (or at least"
                + " require) for an encrypted channel, switch the server to scram-sha-256, or set"
                + " allowUnencryptedPasswordAuth=true to send it anyway.";
    }

    /** The disclosure warning, or {@code null} over TLS or a local Unix socket. Package-private for tests. */
    static @Nullable String passwordOverPlaintextWarning(
            AuthMethod method, boolean tls, @Nullable String host, int port) {
        boolean unixSocket = host == null || host.isEmpty() || host.startsWith("/");
        if (tls || unixSocket) {
            return null;
        }
        String exposure =
                method == AuthMethod.CLEARTEXT ? "the password itself" : "an offline-crackable password digest";
        return "the server requested " + method.token() + " authentication over an unencrypted connection to "
                + host + ":" + port + ": " + exposure + " is visible to any network observer."
                + " Use sslmode=verify-full (or at least require) for an encrypted channel, or set"
                + " require_auth=!password,!md5 to refuse these methods.";
    }

    /** Resolves the credential for {@code method}, failing if neither a provider nor a password yields one. */
    private Secret requireSecret(AuthMethod method, AuthExchange exchange) {
        Secret secret = resolveSecret(method, exchange);
        if (secret == null) {
            throw new PgAuthenticationException("server requested a password but none was configured");
        }
        return secret;
    }

    /**
     * Resolves the credential as a fresh driver-owned {@link Secret} the caller must close: from the
     * {@link AuthenticationProvider} when one is set (which may inspect {@code method} and throw to
     * reject the mechanism), otherwise a copy of the configured password (the config's own
     * {@link Secret} is left intact). Returns {@code null} when no credential is available.
     */
    private @Nullable Secret resolveSecret(AuthMethod method, AuthExchange exchange) {
        if (provider != null) {
            AuthenticationContext context = new AuthenticationContext(
                    method,
                    exchange.config().user(),
                    exchange.host(),
                    exchange.port(),
                    exchange.config().database(),
                    exchange.isTls());
            char[] chars = provider.getPassword(context);
            if (chars == null) {
                return null;
            }
            try {
                return Secret.of(chars);
            } finally {
                Arrays.fill(chars, '\0');
            }
        }
        Secret configured = exchange.config().password();
        return configured == null ? null : Secret.of(configured.chars());
    }
}
