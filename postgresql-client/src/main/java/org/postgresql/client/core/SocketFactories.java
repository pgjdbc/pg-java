package org.postgresql.client.core;

import java.lang.reflect.InvocationTargetException;
import java.util.Objects;
import javax.net.SocketFactory;
import org.jspecify.annotations.Nullable;

/**
 * Instantiates the user-supplied {@link SocketFactory} named by the {@code socketFactory}
 * connection parameter (libpq has no analogue; the semantics match pgjdbc: the class is loaded by
 * name and constructed with the {@code socketFactoryArg} String when one is set, else no-arg).
 * Used for unix-socket libraries, proxies, and test fault injection.
 */
final class SocketFactories {

    private SocketFactories() {}

    /**
     * Returns the configured factory, or {@code null} when the config names none.
     *
     * <p>The class is resolved with {@code initialize=false} and checked for assignability to
     * {@link SocketFactory} <em>before</em> its static initializer or constructor can run, matching
     * the authentication-plugin loader (N2.9): naming a class here must not be enough to execute
     * its code.
     */
    static @Nullable SocketFactory create(PgConnectionConfig config) {
        String className = config.socketFactory();
        if (className == null || className.isEmpty()) {
            return null;
        }
        try {
            Class<?> klass = Class.forName(className, false, SocketFactories.class.getClassLoader());
            if (!SocketFactory.class.isAssignableFrom(klass)) {
                throw new PgConfigurationException(
                        "socketFactory class " + className + " does not extend javax.net.SocketFactory");
            }
            String arg = config.socketFactoryArg();
            Object factory = arg != null
                    ? klass.getDeclaredConstructor(String.class).newInstance(arg)
                    : klass.getDeclaredConstructor().newInstance();
            return (SocketFactory) factory;
        } catch (PgException e) {
            throw e;
        } catch (InvocationTargetException e) {
            Throwable cause = Objects.requireNonNullElse(e.getCause(), e);
            throw new PgConfigurationException("socketFactory " + className + " constructor threw: " + cause, cause);
        } catch (ReflectiveOperationException e) {
            throw new PgConfigurationException("failed to instantiate socketFactory " + className + ": " + e, e);
        }
    }
}
