package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.Secret;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.SASLInitialResponse;
import com.jackdb.pgjava.protocol.message.SASLResponse;
import com.ongres.scram.client.ScramClient;
import com.ongres.scram.common.StringPreparation;
import com.ongres.scram.common.exception.ScramException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Drives one SASL SCRAM exchange via the ongres scram-client, spanning the three server
 * messages: {@code AuthenticationSASL} (mechanism list), {@code AuthenticationSASLContinue}
 * (server-first), and {@code AuthenticationSASLFinal} (server-final, which carries the server
 * signature this client verifies).
 *
 * <p>This commit implements SCRAM-SHA-256 without channel binding; SCRAM-SHA-256-PLUS and the
 * channelBinding policy are layered on in the next commit. PostgreSQL ignores the SCRAM
 * username (the startup user is authoritative), so {@code "*"} is sent (ADR-0009).
 */
final class ScramAuthentication {

    private final ScramClient client;

    private ScramAuthentication(ScramClient client) {
        this.client = client;
    }

    /** Builds the client, selects a mechanism, and sends the client-first message. */
    static ScramAuthentication begin(AuthenticationRequest.Sasl request, AuthExchange exchange) {
        Secret password = exchange.config().password();
        if (password == null) {
            throw new PgAuthenticationException(
                    "server requested SASL authentication but no password was configured");
        }
        List<String> mechanisms = selectMechanisms(request.mechanisms());
        ScramClient client = ScramClient.builder()
                .advertisedMechanisms(mechanisms)
                .username("*")
                .password(password.chars())
                .stringPreparation(StringPreparation.POSTGRESQL_PREPARATION)
                .build();

        String clientFirst = client.clientFirstMessage().toString();
        exchange.send(new SASLInitialResponse(
                client.getScramMechanism().getName(), clientFirst.getBytes(StandardCharsets.UTF_8)));
        return new ScramAuthentication(client);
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
     * The mechanisms to offer the client library. For now the channel-binding variants are
     * filtered out (plain SCRAM-SHA-256); the next commit selects PLUS per the channelBinding
     * policy.
     */
    private static List<String> selectMechanisms(List<String> advertised) {
        List<String> plain = advertised.stream().filter(name -> !name.endsWith("-PLUS")).toList();
        if (plain.isEmpty()) {
            throw new PgAuthenticationException(
                    "server offered only channel-binding SCRAM mechanisms, which are not yet supported: "
                            + advertised);
        }
        return plain;
    }
}
