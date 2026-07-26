package org.postgresql.client.core.auth;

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
            boolean useChannelBinding = decideChannelBinding(
                    exchange.config().channelBinding(), exchange.isTls(), serverOffersPlus, channelBinding);

            ScramClient.FinalBuildStage builder = ScramClient.builder()
                    .advertisedMechanisms(useChannelBinding ? advertised : nonPlus(advertised))
                    .username("*")
                    .password(password.chars())
                    .stringPreparation(StringPreparation.POSTGRESQL_PREPARATION);
            if (useChannelBinding) {
                builder = builder.channelBinding(TLS_SERVER_END_POINT, channelBinding);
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
        try {
            client.serverFirstMessage(new String(request.data(), StandardCharsets.UTF_8));
            String clientFinal = client.clientFinalMessage().toString();
            exchange.send(new SASLResponse(clientFinal.getBytes(StandardCharsets.UTF_8)));
        } catch (ScramException e) {
            throw new PgAuthenticationException("invalid SCRAM server-first message", e);
        }
    }

    /** Verifies the server-final message (server signature); throws on mismatch. */
    void finish(AuthenticationRequest.SaslFinal request) {
        try {
            client.serverFinalMessage(new String(request.data(), StandardCharsets.UTF_8));
        } catch (ScramException e) {
            throw new PgAuthenticationException("SCRAM server signature verification failed", e);
        }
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
     * Decides whether to use SCRAM channel binding under the policy, with downgrade
     * protection: {@code require} demands TLS, channel-binding data, and a server-offered
     * PLUS mechanism (a missing PLUS offer is treated as a possible downgrade); {@code prefer}
     * uses it when all three are available; {@code disable} never does.
     */
    private static boolean decideChannelBinding(
            ChannelBindingMode mode, boolean isTls, boolean serverOffersPlus, byte @Nullable [] channelBinding) {
        return switch (mode) {
            case DISABLE -> false;
            case PREFER -> isTls && channelBinding != null && serverOffersPlus;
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

    /** The advertised mechanisms with the channel-binding (PLUS) variants removed. */
    private static List<String> nonPlus(List<String> advertised) {
        List<String> plain =
                advertised.stream().filter(name -> !name.endsWith("-PLUS")).toList();
        if (plain.isEmpty()) {
            throw new PgAuthenticationException(
                    "server offered only channel-binding SCRAM mechanisms but channel binding is not in use: "
                            + advertised);
        }
        return plain;
    }
}
