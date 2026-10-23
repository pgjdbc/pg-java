package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.SocketFactory;
import org.junit.jupiter.api.Test;
import org.postgresql.PGProperty;
import org.postgresql.core.SocketFactoryFactory;

/**
 * {@link ObjectFactory} instantiates a class named by a connection property. The contract worth
 * pinning is the ordering: a class of the wrong type is rejected on the {@link Class}, before any
 * constructor runs, because these names come from user configuration and a misconfigured one must
 * not execute code on its way to being rejected.
 */
class ObjectFactoryTest {

    /** Records whether it was ever constructed; it is not a SocketFactory, so it should not be. */
    public static class NotASocketFactory {
        static boolean instantiated;

        public NotASocketFactory() {
            instantiated = true;
            throw new AssertionError("this constructor must never run");
        }
    }

    static final AtomicBoolean STATIC_INIT_RAN = new AtomicBoolean();

    /** Not a SocketFactory, with a static initializer; named only by string so nothing else loads it. */
    public static class StaticInitProbe {
        static {
            STATIC_INIT_RAN.set(true);
        }
    }

    /** Takes the Properties constructor, which is the one ObjectFactory prefers. */
    public static class CapturingSocketFactory extends SocketFactory {
        final Properties properties;

        public CapturingSocketFactory(Properties properties) {
            this.properties = properties;
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            throw new IOException("not a real factory");
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            throw new IOException("not a real factory");
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            throw new IOException("not a real factory");
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            throw new IOException("not a real factory");
        }
    }

    /** Has only a String constructor, so it exercises the tryString fallback. */
    public static class StringArgSocketFactory extends CapturingSocketFactory {
        final String argument;

        public StringArgSocketFactory(String argument) {
            super(new Properties());
            this.argument = argument;
        }
    }

    @Test
    void rejectsAWrongTypedClassWithoutConstructingIt() {
        NotASocketFactory.instantiated = false;
        Properties props = new Properties();

        assertThrows(
                ClassCastException.class,
                () -> ObjectFactory.instantiate(
                        SocketFactory.class, NotASocketFactory.class.getName(), props, false, null));
        assertFalse(NotASocketFactory.instantiated, "the wrong-typed class must not have been constructed");
    }

    @Test
    void rejectsAWrongTypedClassWithoutInitializingIt() {
        assertThrows(
                ClassCastException.class,
                () -> ObjectFactory.instantiate(
                        SocketFactory.class,
                        ObjectFactoryTest.class.getName() + "$StaticInitProbe",
                        new Properties(),
                        false,
                        null));
        assertFalse(STATIC_INIT_RAN.get(), "the wrong-typed class's static initializer must not have run");
    }

    @Test
    void prefersThePropertiesConstructor() throws Exception {
        Properties props = new Properties();
        props.setProperty("x-acme-customfield", "from-properties");

        SocketFactory factory = ObjectFactory.instantiate(
                SocketFactory.class, CapturingSocketFactory.class.getName(), props, true, "ignored");

        assertSame(props, assertInstanceOf(CapturingSocketFactory.class, factory).properties);
    }

    @Test
    void fallsBackToTheStringConstructorWhenAsked() throws Exception {
        SocketFactory factory = ObjectFactory.instantiate(
                SocketFactory.class, StringArgSocketFactory.class.getName(), new Properties(), true, "the-arg");

        assertEquals("the-arg", assertInstanceOf(StringArgSocketFactory.class, factory).argument);
    }

    @Test
    void socketFactoryFactoryPassesTheConnectionPropertiesThrough() throws Exception {
        Properties props = new Properties();
        PGProperty.SOCKET_FACTORY.set(props, CapturingSocketFactory.class.getName());
        props.setProperty("x-acme-customfield", "from-properties");

        SocketFactory factory = SocketFactoryFactory.getSocketFactory(props);

        assertSame(props, assertInstanceOf(CapturingSocketFactory.class, factory).properties);
    }

    @Test
    void socketFactoryFactoryDefaultsWhenThePropertyIsUnset() throws Exception {
        assertSame(SocketFactory.getDefault(), SocketFactoryFactory.getSocketFactory(new Properties()));
    }
}
