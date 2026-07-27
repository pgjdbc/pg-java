package org.postgresql;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.sql.Wrapper;

/** Shared plumbing for the compat dynamic proxies (the connection and statement vendor rings). */
final class CompatProxies {

    private CompatProxies() {}

    /**
     * Handles the {@link Wrapper} and Object methods every compat proxy answers identically:
     * unwrap/isWrapperFor (proxy identity first, then the delegate), identity hashCode/equals, and
     * a labeled toString. Returns null when {@code method} is none of these, so the caller routes
     * it onward -- null is never a valid result for any of the handled methods.
     */
    static Object invokeCommon(Object proxy, Wrapper delegate, String label, Method method, Object[] args)
            throws SQLException {
        return switch (method.getName()) {
            case "unwrap" -> {
                Class<?> iface = (Class<?>) args[0];
                yield iface.isInstance(proxy) ? proxy : delegate.unwrap(iface);
            }
            case "isWrapperFor" -> {
                Class<?> iface = (Class<?>) args[0];
                yield iface.isInstance(proxy) || delegate.isWrapperFor(iface);
            }
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> label + "[" + delegate + "]";
            default -> null;
        };
    }

    /** The wording every refusal shares, so a method name reads the same wherever it is refused. */
    private static final String UNSUPPORTED = " is not supported by the pg-java pgjdbc compat layer";

    /** Refuses a pgjdbc method the compat layer does not implement. */
    static UnsupportedOperationException unsupported(String method) {
        return new UnsupportedOperationException(method + UNSUPPORTED);
    }

    /** Refuses a pgjdbc method, saying what the driver does instead. */
    static UnsupportedOperationException unsupported(String method, String because) {
        return new UnsupportedOperationException(method + UNSUPPORTED + ": " + because);
    }

    /** Invokes {@code method} on {@code target}, unwrapping the reflective exception wrapper. */
    static Object invokeOn(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
