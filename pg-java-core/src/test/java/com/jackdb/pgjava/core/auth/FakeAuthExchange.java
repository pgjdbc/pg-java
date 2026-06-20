package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.protocol.message.FrontendMessage;
import java.util.ArrayList;
import java.util.List;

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
        sent.add(message);
    }

    @Override
    public PgConnectionConfig config() {
        return config;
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
