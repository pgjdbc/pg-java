package org.postgresql.client.compat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.sql.ConnectionEvent;
import javax.sql.ConnectionEventListener;
import javax.sql.PooledConnection;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;

/**
 * Logical handles from the compat pooling and XA sources get what {@code Driver.connect} gives a
 * plain connection, plus pgjdbc's {@code defaultAutoCommit}, and events name the compat object.
 */
class CompatPooledConnectionTest {

    /** Records the calls made on the native logical handle. */
    private final List<String> calls = new ArrayList<>();

    private ConnectionEventListener nativeListener;

    private Connection nativeHandle() {
        return (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().startsWith("set")) {
                        calls.add(method.getName() + "=" + args[0]);
                    }
                    return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> method.getReturnType() == boolean.class ? false : null;
                    };
                });
    }

    private PooledConnection nativePooled() {
        return (PooledConnection) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {PooledConnection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getConnection" -> {
                            return nativeHandle();
                        }
                        case "addConnectionEventListener" -> nativeListener = (ConnectionEventListener) args[0];
                        default -> {
                            // nothing else is exercised
                        }
                    }
                    return null;
                });
    }

    @Test
    void handlesCarryTheVendorRingReadOnlyAndAutoCommit() throws Exception {
        Properties bag = new Properties();
        bag.setProperty("readOnly", "true");
        CompatPooledConnection pooled = new CompatPooledConnection(nativePooled(), bag, false);

        Connection handle = pooled.getConnection();

        assertInstanceOf(PGConnection.class, handle);
        assertEquals(List.of("setAutoCommit=false", "setReadOnly=true"), calls);
    }

    @Test
    void noDefaultAutoCommitLeavesTheHandleAlone() throws Exception {
        new CompatPooledConnection(nativePooled(), new Properties(), null).getConnection();
        assertEquals(List.of(), calls);
    }

    @Test
    void eventsNameTheCompatPooledConnection() {
        CompatPooledConnection pooled = new CompatPooledConnection(nativePooled(), new Properties(), null);
        List<Object> sources = new ArrayList<>();
        pooled.addConnectionEventListener(new ConnectionEventListener() {
            @Override
            public void connectionClosed(ConnectionEvent event) {
                sources.add(event.getSource());
            }

            @Override
            public void connectionErrorOccurred(ConnectionEvent event) {
                sources.add(event.getSource());
            }
        });

        nativeListener.connectionClosed(new ConnectionEvent(nativePooled()));

        assertEquals(1, sources.size());
        assertSame(pooled, sources.get(0));
    }
}
