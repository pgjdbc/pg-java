package org.postgresql.client.core.auth;

import com.ongres.scram.client.ChannelBindingPolicy;
import com.ongres.scram.client.ScramClient;
import com.ongres.scram.common.StringPreparation;
import com.ongres.scram.common.exception.ScramException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.ChannelBindingMode;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.Secret;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.SASLInitialResponse;
import org.postgresql.client.protocol.message.SASLResponse;

/**
 * Drives one SASL SCRAM exchange via the ongres scram-client, spanning the three server
 * messages: {@code AuthenticationSASL} (mechanism list), {@code AuthenticationSASLContinue}
 * (server-first), and {@code AuthenticationSASLFinal} (server-final, which carries the server
 * signature this client verifies).
 *
 * <p>Supports SCRAM-SHA-256 and SCRAM-SHA-256-PLUS (channel binding over
 * {@code tls-server-end-point}), governed by the {@link ChannelBindingMode} policy with
 * downgrade protection. PostgreSQL ignores the SCRAM username (the startup user is
 * authoritative), so {@code "*"} is sent (ADR-0009).
 */
final class ScramMechanism {

    private static final String TLS_SERVER_END_POINT = "tls-server-end-point";

    private final ScramClient client;
    private final Secret password;
    private boolean complete;

    private ScramMechanism(ScramClient client, Secret password) {
        this.client = client;
        this.password = password;
    }

    /**
     * Builds the client, selects a mechanism, and sends the client-first message. Takes ownership of
     * {@code password} (a driver-owned secret resolved by the caller); the returned instance holds it
     * until {@link #close} zeroes it. If this method throws before returning, it zeroes
     * {@code password} itself, since no instance escapes to own it.
     */
    static ScramMechanism begin(AuthenticationRequest.Sasl request, AuthExchange exchange, Secret password) {
        try {
            List<String> advertised = request.mechanisms();
            boolean serverOffersPlus = advertised.stream().anyMatch(name -> name.endsWith("-PLUS"));
            byte[] channelBinding = exchange.isTls() ? exchange.channelBindingData() : null;
            ChannelBindingMode mode = exchange.config().channelBinding();
            boolean bindingAvailable =
                    channelBindingAvailable(mode, exchange.isTls(), serverOffersPlus, channelBinding);
            if (!bindingAvailable) {
                requireNonPlusOffer(advertised);
            }

            ScramClient.FinalBuildStage builder = ScramClient.builder()
                    .advertisedMechanisms(advertised)
                    .username("*")
                    .password(password.chars())
                    .stringPreparation(StringPreparation.POSTGRESQL_PREPARATION);
            if (bindingAvailable) {
                // Hand over the binding data even when the server advertised no -PLUS mechanism.
                // The client-first gs2 header then reads "y" ("I support channel binding, you did
                // not offer it") rather than "n" ("I do not support it"), and a genuine server that
                // did advertise -PLUS rejects the exchange -- which is how a man in the middle that
                // stripped the offer gets caught (RFC 5802 section 6). Passing "n" here would make
                // the strip undetectable.
                builder = builder.channelBinding(TLS_SERVER_END_POINT, channelBinding);
                if (mode == ChannelBindingMode.REQUIRE) {
                    builder = builder.channelBindingPolicy(ChannelBindingPolicy.REQUIRE);
                }
            }
            ScramClient client = builder.build();

            String clientFirst = client.clientFirstMessage().toString();
            exchange.send(new SASLInitialResponse(
                    client.getScramMechanism().getName(), clientFirst.getBytes(StandardCharsets.UTF_8)));
            return new ScramMechanism(client, password);
        } catch (RuntimeException e) {
            password.close();
            throw e;
        }
    }

    /** Processes the server-first message and sends the client-final message. */
    void continueExchange(AuthenticationRequest.SaslContinue request, AuthExchange exchange) {
        String clientFinal;
        try {
            client.serverFirstMessage(new String(request.data(), StandardCharsets.UTF_8));
            clientFinal = client.clientFinalMessage().toString();
        } catch (ScramException | IllegalArgumentException e) {
            // The SCRAM client reports a bad base64 salt or a non-positive iteration count as an
            // IllegalArgumentException; it is still the server's malformed message (ADR-0007).
            throw new PgAuthenticationException("invalid SCRAM server-first message", e);
        }
        exchange.send(new SASLResponse(clientFinal.getBytes(StandardCharsets.UTF_8)));
    }

    /** Verifies the server-final message (server signature); throws on mismatch. */
    void finish(AuthenticationRequest.SaslFinal request) {
        try {
            client.serverFinalMessage(new String(request.data(), StandardCharsets.UTF_8));
        } catch (ScramException | IllegalArgumentException e) {
            throw new PgAuthenticationException("SCRAM server signature verification failed", e);
        }
        complete = true;
    }

    /** Whether the server-final message arrived and its signature verified. */
    boolean isComplete() {
        return complete;
    }

    /**
     * Zeroes the driver-owned password. Called by the authenticator's {@code cleanup()} on every
     * handshake exit -- including a failed login, which never reaches the SASL final message -- so
     * the secret does not linger on the heap (ADR-0010). Idempotent.
     */
    void close() {
        password.close();
    }

    /**
     * Whether this connection can do channel binding at all, under the policy, with downgrade
     * protection: {@code require} demands TLS, channel-binding data, and a server-offered PLUS
     * mechanism (a missing PLUS offer is treated as a possible downgrade); {@code prefer} needs
     * only TLS and binding data, and leaves the mechanism choice to the SCRAM client (PLUS when
     * the server offers it, otherwise plain SCRAM under the gs2 {@code y} flag); {@code disable}
     * never does.
     */
    private static boolean channelBindingAvailable(
            ChannelBindingMode mode, boolean isTls, boolean serverOffersPlus, byte @Nullable [] channelBinding) {
        return switch (mode) {
            case DISABLE -> false;
            case PREFER -> isTls && channelBinding != null;
            case REQUIRE -> {
                if (!isTls) {
                    throw new PgAuthenticationException("channelBinding=require needs a TLS connection");
                }
                if (channelBinding == null) {
                    throw new PgAuthenticationException(
                            "channelBinding=require but no tls-server-end-point data is available from the TLS session");
                }
                if (!serverOffersPlus) {
                    throw new PgAuthenticationException(
                            "channelBinding=require but the server does not offer SCRAM channel binding "
                                    + "(possible downgrade attack)");
                }
                yield true;
            }
        };
    }

    /**
     * Refuses a mechanism list with no plain variant when channel binding is not available:
     * negotiating a PLUS mechanism whose binding is not actually in effect is not an option.
     */
    private static void requireNonPlusOffer(List<String> advertised) {
        if (advertised.stream().noneMatch(name -> !name.endsWith("-PLUS"))) {
            throw new PgAuthenticationException(
                    "server offered only channel-binding SCRAM mechanisms but channel binding is not in use: "
                            + advertised);
        }
    }
}
