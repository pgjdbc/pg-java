package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.SocketFactory;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.transport.SocketTransport;

/** Covers the socketFactory connection parameter: instantiation semantics and the connect path. */
class SocketFactoriesTest {

    /** A no-arg factory that counts the sockets it creates. */
    public static class CountingFactory extends SocketFactory {

        static final AtomicInteger CREATED = new AtomicInteger();

        @Override
        public Socket createSocket() {
            CREATED.incrementAndGet();
            return new Socket();
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return SocketFactory.getDefault().createSocket(host, port);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return SocketFactory.getDefault().createSocket(host, port, localHost, localPort);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return SocketFactory.getDefault().createSocket(host, port);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return SocketFactory.getDefault().createSocket(address, port, localAddress, localPort);
        }
    }

    /** A factory requiring the pgjdbc-style String constructor argument. */
    public static class ArgFactory extends CountingFactory {

        static volatile String lastArg;

        public ArgFactory(String arg) {
            lastArg = arg;
        }
    }

    /** Not a SocketFactory at all. */
    public static class NotAFactory {}

    /** Records that {@link HostileNotAFactory} ran, without the test having to touch that class. */
    static final class InitializationRecorder {
        static volatile boolean ran;

        private InitializationRecorder() {}
    }

    /**
     * Not a SocketFactory either, and its static initializer records that it ran. Naming a class in
     * the socketFactory parameter must not be enough to execute its code (N2.9). The flag lives in
     * a separate class because reading a static field of this one would initialize it.
     */
    public static class HostileNotAFactory {
        static {
            InitializationRecorder.ran = true;
        }
    }

    private static PgConnectionConfig config(String factory, String arg) {
        PgConnectionConfig.Builder builder =
                PgConnectionConfig.builder().host("localhost").user("test");
        if (factory != null) {
            builder.socketFactory(factory);
        }
        if (arg != null) {
            builder.socketFactoryArg(arg);
        }
        return builder.build();
    }

    @Test
    void absentFactoryYieldsNull() {
        assertNull(SocketFactories.create(config(null, null)));
    }

    @Test
    void noArgFactoryInstantiates() {
        assertInstanceOf(CountingFactory.class, SocketFactories.create(config(CountingFactory.class.getName(), null)));
    }

    @Test
    void argFactoryReceivesTheArgument() {
        SocketFactory factory = SocketFactories.create(config(ArgFactory.class.getName(), "hello"));
        assertInstanceOf(ArgFactory.class, factory);
        assertEquals("hello", ArgFactory.lastArg);
    }

    @Test
    void unknownClassAndNonFactoryClassAreConfigurationErrors() {
        assertThrows(PgConfigurationException.class, () -> SocketFactories.create(config("com.example.NoSuch", null)));
        assertThrows(
                PgConfigurationException.class,
                () -> SocketFactories.create(config(NotAFactory.class.getName(), null)));
        // An arg is configured but the factory has no String constructor.
        assertThrows(
                PgConfigurationException.class,
                () -> SocketFactories.create(config(CountingFactory.class.getName(), "boom")));
    }

    @Test
    void aClassThatIsNotAFactoryIsNeverInitialized() {
        // The assignability check runs before the class initializer, so a class named here cannot
        // run code merely by being named -- the same rule the authentication-plugin loader follows.
        assertThrows(
                PgConfigurationException.class,
                () -> SocketFactories.create(config(HostileNotAFactory.class.getName(), null)));
        assertFalse(InitializationRecorder.ran, "the rejected class must not have been initialized");
    }

    @Test
    void connectCreatesTheSocketThroughTheFactory() throws IOException {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int before = CountingFactory.CREATED.get();
            SocketTransport transport = SocketTransport.connect(
                    new HostAndPort(server.getInetAddress().getHostAddress(), server.getLocalPort()),
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(5),
                    true,
                    false,
                    new CountingFactory());
            try {
                assertTrue(transport.isOpen());
                assertEquals(before + 1, CountingFactory.CREATED.get());
            } finally {
                transport.close();
            }
        }
    }
}
