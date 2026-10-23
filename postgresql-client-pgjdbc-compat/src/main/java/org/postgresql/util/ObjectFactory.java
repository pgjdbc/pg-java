package org.postgresql.util;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.Properties;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.util.ObjectFactory}: instantiates a
 * user-named class for a connection property, preferring a {@code (Properties)} constructor, then a
 * {@code (String)} one, then the no-argument one.
 *
 * <p>The type check happens on the loaded {@link Class}, before any constructor runs, so a class
 * that is simply the wrong type never gets a chance to execute its constructor. That ordering is the
 * point of the contract, not an implementation detail: these classes come from connection
 * properties, and a misconfigured one must not run code on the way to being rejected.
 */
public final class ObjectFactory {

    private ObjectFactory() {}

    /**
     * A new instance of {@code classname}, which must be a {@code expectedClass}.
     *
     * @param tryString whether a single-{@link String} constructor is acceptable
     * @param stringarg the argument for that constructor
     * @throws ClassCastException when {@code classname} is not a {@code expectedClass}
     */
    public static <T> T instantiate(
            Class<T> expectedClass, String classname, Properties info, boolean tryString, String stringarg)
            throws ClassNotFoundException, NoSuchMethodException, InstantiationException, IllegalAccessException,
                    InvocationTargetException {
        // initialize=false: the static initializer must not run either, until the type check passes.
        Class<?> loaded = Class.forName(classname, false, resolveClassLoader(expectedClass));
        if (!expectedClass.isAssignableFrom(loaded)) {
            throw new ClassCastException(
                    "the class " + classname + " is not a " + expectedClass.getName() + ", so it was not instantiated");
        }
        Class<? extends T> cls = loaded.asSubclass(expectedClass);

        Object[] args = {info};
        Constructor<? extends T> ctor = constructorOrNull(cls, Properties.class);
        if (ctor == null && tryString) {
            ctor = constructorOrNull(cls, String.class);
            args = new String[] {stringarg};
        }
        if (ctor == null) {
            ctor = cls.getConstructor();
            args = new Object[0];
        }
        return ctor.newInstance(args);
    }

    private static <T> Constructor<? extends T> constructorOrNull(Class<? extends T> cls, Class<?> parameter) {
        try {
            return cls.getConstructor(parameter);
        } catch (NoSuchMethodException absent) {
            return null;
        }
    }

    /**
     * The context class loader when it can see {@code expectedClass}, else the one that loaded this
     * class. pgjdbc makes the choice configurable through {@code classLoaderStrategy}; that property
     * is classified UNSUPPORTED here, so the sole strategy is the one that works in a container
     * without being told about it.
     */
    private static ClassLoader resolveClassLoader(Class<?> expectedClass) {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        if (context != null) {
            try {
                if (context.loadClass(expectedClass.getName()) == expectedClass) {
                    return context;
                }
            } catch (ClassNotFoundException notVisible) {
                // fall through to this class's own loader
            }
        }
        return ObjectFactory.class.getClassLoader();
    }
}
