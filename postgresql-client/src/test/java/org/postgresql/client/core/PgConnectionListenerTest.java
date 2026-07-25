package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PgConnectionListenerTest {

    private static PgNotice notice() {
        return new PgNotice(new PgServerMessage(
                "NOTICE", "NOTICE", "00000", "hi", null, null, null, null, null, null, null, null, null, null, null,
                null, null, null));
    }

    @Test
    void noOpIgnoresEveryEvent() {
        PgConnectionListener listener = PgConnectionListener.NO_OP;
        assertDoesNotThrow(() -> {
            listener.onConnectionOpened();
            listener.onNotice(notice());
            listener.onNotification(new PgNotification(1, "ch", "p"));
            listener.onParameterStatus("TimeZone", "UTC");
            listener.onConnectionClosed();
        });
    }

    @Test
    void overridingOnlyOneCallbackWorks() {
        AtomicInteger notices = new AtomicInteger();
        PgConnectionListener listener = new PgConnectionListener() {
            @Override
            public void onNotice(PgNotice n) {
                notices.incrementAndGet();
            }
        };
        listener.onConnectionOpened(); // default no-op
        listener.onNotice(notice());
        assertEquals(1, notices.get());
    }

    @Test
    void compositeFansOutInOrder() {
        List<String> calls = new ArrayList<>();
        PgConnectionListener a = new PgConnectionListener() {
            @Override
            public void onNotification(PgNotification n) {
                calls.add("a:" + n.channel());
            }
        };
        PgConnectionListener b = new PgConnectionListener() {
            @Override
            public void onNotification(PgNotification n) {
                calls.add("b:" + n.channel());
            }
        };

        PgConnectionListener composite = PgConnectionListener.of(a, b);
        composite.onNotification(new PgNotification(1, "events", ""));
        composite.onParameterStatus("client_encoding", "UTF8"); // both default no-op

        assertEquals(List.of("a:events", "b:events"), calls);
    }

    @Test
    void noOpIsASingleton() {
        assertSame(PgConnectionListener.NO_OP, PgConnectionListener.NO_OP);
    }
}
