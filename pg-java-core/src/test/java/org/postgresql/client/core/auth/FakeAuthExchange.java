package org.postgresql.client.core.auth;

import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.protocol.message.FrontendMessage;
import org.postgresql.client.protocol.message.PasswordMessage;

/** A test {@link AuthExchange} that records the frontend messages an authenticator sends. */
final class FakeAuthExchange implements AuthExchange {

    private final PgConnectionConfig config;
    private final boolean tls;
    private final byte[] channelBinding;
    final List<FrontendMessage> sent = new ArrayList<>();

    FakeAuthExchange(PgConnectionConfig config, boolean tls, byte[] channelBinding) {
        this.config = config;
        this.tls = tls;
        this.channelBinding = channelBinding;
    }

    @Override
    public void send(FrontendMessage message) {
        // The real exchange encodes the message synchronously (copying its bytes into the wire
        // buffer) before send() returns, after which authenticators zero their secret buffers
        // (ADR-0010). Snapshot the secret-bearing bytes here so that later zeroing in the
        // caller's finally block does not blank what we recorded.
        sent.add(snapshot(message));
    }

    private static FrontendMessage snapshot(FrontendMessage message) {
        if (message instanceof PasswordMessage password) {
            return new PasswordMessage(password.password().clone());
        }
        return message;
    }

    @Override
    public PgConnectionConfig config() {
        return config;
    }

    @Override
    public String host() {
        return "test-host";
    }

    @Override
    public int port() {
        return 5432;
    }

    @Override
    public boolean isTls() {
        return tls;
    }

    @Override
    public byte[] channelBindingData() {
        return channelBinding;
    }
}
