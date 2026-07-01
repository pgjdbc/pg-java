package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.AuthMethod;
import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.Secret;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.PasswordMessage;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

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
public final class StandardAuthenticator implements Authenticator {

    private final AuthenticationProvider provider;
    private ScramAuthentication scram;

    /** Uses the configured password as the credential. */
    public StandardAuthenticator() {
        this(null);
    }

    /**
     * Resolves the credential through {@code provider} per connection, falling back to the
     * configured password when {@code provider} is {@code null}.
     */
    public StandardAuthenticator(AuthenticationProvider provider) {
        this.provider = provider;
    }

    @Override
    public void handle(AuthenticationRequest request, AuthExchange exchange) {
        switch (request) {
            case AuthenticationRequest.CleartextPassword ignored -> cleartextPassword(exchange);
            case AuthenticationRequest.Md5Password md5 -> md5Password(md5, exchange);
            case AuthenticationRequest.Sasl sasl ->
                scram = ScramAuthentication.begin(sasl, exchange, requireSecret(AuthMethod.SCRAM, exchange));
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

    /** Zeroes the driver-owned SCRAM secret if one is in flight; a no-op otherwise. */
    @Override
    public void cleanup() {
        if (scram != null) {
            scram.close();
        }
    }

    private ScramAuthentication requireScram() {
        if (scram == null) {
            throw new PgAuthenticationException("received a SASL continuation before the SASL exchange began");
        }
        return scram;
    }

    /** Sends the password in clear (it should only be used over TLS; see the require_auth policy). */
    private void cleartextPassword(AuthExchange exchange) {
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
        try (Secret password = requireSecret(AuthMethod.MD5, exchange)) {
            byte[] passwordBytes = password.toUtf8Bytes();
            byte[] userBytes = exchange.config().user().getBytes(StandardCharsets.UTF_8);
            byte[] encoded = Md5Authentication.encode(passwordBytes, userBytes, request.salt());
            Arrays.fill(passwordBytes, (byte) 0);
            try {
                exchange.send(new PasswordMessage(encoded));
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        }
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
    private Secret resolveSecret(AuthMethod method, AuthExchange exchange) {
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
